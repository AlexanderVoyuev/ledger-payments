package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.KafkaTestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.AlterConfigOp
import org.apache.kafka.clients.admin.ConfigEntry
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.errors.RecordTooLargeException
import org.apache.kafka.common.serialization.StringDeserializer
import org.awaitility.Awaitility.await
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration
import org.springframework.context.annotation.Import
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.kafka.KafkaContainer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The test calls the relay itself: a slice does not start its schedule. It commits, or the relay would see nothing. */
@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class, KafkaAutoConfiguration::class)
@Import(TestcontainersConfiguration::class, KafkaTestcontainersConfiguration::class, OutboxWriter::class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class OutboxRelayTest(
    @Autowired private val outbox: OutboxWriter,
    @Autowired private val jooq: DSLContext,
    @Autowired private val kafkaTemplate: KafkaTemplate<String, String>,
    @Autowired private val kafka: KafkaContainer,
) {
    private val relay = OutboxRelay(jooq, kafkaTemplate, Clock.fixed(NOW, ZoneOffset.UTC))

    /**
     * The key is the transfer's id (publish-transfer-events.md Q3), and the event's own id is a header, so a consumer
     * can skip a repeat before it reads the event (Rule 4). Once Kafka has taken it, the event is not sent again.
     */
    @Test
    fun publishesAWaitingEventOnceAndMarksIt() {
        val t1 = completedTransfer()
        outbox.publish(t1, NOW)
        val waiting = jooq.fetchSingle(OUTBOX_EVENT, OUTBOX_EVENT.EVENT_KEY.eq(t1.id.value))
        waiting.publishedAt shouldBe null

        relay.publishStoredEvents()
        relay.publishStoredEvents()

        published(t1).map { Message(it.key(), eventId(it), it.value()) } shouldBe
            listOf(Message(t1.id.value.toString(), waiting.eventId.toString(), waiting.payload.data()))
        jooq.fetchValue(OUTBOX_EVENT.PUBLISHED_AT, OUTBOX_EVENT.EVENT_KEY.eq(t1.id.value)) shouldBe NOW
    }

    /**
     * An event that Kafka refuses is tried again after pauses that grow from 200 ms to 10 seconds, and start from 200
     * ms again once an event was published (publish-transfer-events.md Q7). While Kafka refuses, a run that tries the
     * event fails, and a run inside the pause does nothing. Only the test moves this relay's clock.
     */
    @Test
    fun triesARefusedEventAgainAfterGrowingPauses() {
        var now = NOW
        val pausingRelay = OutboxRelay(jooq, kafkaTemplate, ClockShowing { now })
        val triesAgainAfterExactly = { pauseMillis: Long ->
            now += Duration.ofMillis(pauseMillis - 1)
            withClue("1 ms before the pause of $pauseMillis ms ends") { pausingRelay.publishStoredEvents() }
            now += Duration.ofMillis(1)
            withClue("after the pause of $pauseMillis ms") { assertRefusedByKafka(pausingRelay) }
        }
        // The topic exists once something is published.
        outbox.publish(completedTransfer(), NOW)
        pausingRelay.publishStoredEvents()

        try {
            setLargestMessage("100")
            val t1 = completedTransfer().also { outbox.publish(it, NOW) }
            assertRefusedByKafka(pausingRelay)
            listOf<Long>(200, 400, 800, 1600, 3200, 6400, 10_000, 10_000).forEach(triesAgainAfterExactly)

            setLargestMessage("1048588")
            now += Duration.ofSeconds(10)
            pausingRelay.publishStoredEvents()
            published(t1).size shouldBe 1

            setLargestMessage("100")
            outbox.publish(completedTransfer(), NOW)
            assertRefusedByKafka(pausingRelay)
            triesAgainAfterExactly(200)
        } finally {
            // Tests share the topic and the outbox: leave no limit and no waiting event behind.
            setLargestMessage("1048588")
            relay.publishStoredEvents()
        }
    }

    private fun assertRefusedByKafka(relay: OutboxRelay) {
        val failure = shouldThrow<Exception> { relay.publishStoredEvents() }
        generateSequence<Throwable>(failure) { it.cause }.last().shouldBeInstanceOf<RecordTooLargeException>()
    }

    /** The largest message, in bytes, that Kafka takes on the topic. Returns once the broker reports the new limit. */
    private fun setLargestMessage(bytes: String) {
        val topic = ConfigResource(ConfigResource.Type.TOPIC, TOPIC)
        val limit = AlterConfigOp(ConfigEntry("max.message.bytes", bytes), AlterConfigOp.OpType.SET)
        Admin.create(mapOf<String, Any>(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers)).use {
            it.incrementalAlterConfigs(mapOf(topic to listOf(limit))).all().get(10, TimeUnit.SECONDS)
            await("Kafka takes at most $bytes bytes").atMost(Duration.ofSeconds(10)).until {
                val settings = it.describeConfigs(listOf(topic)).all().get(10, TimeUnit.SECONDS)
                settings.getValue(topic).get("max.message.bytes").value() == bytes
            }
        }
    }

    private data class Message(
        val key: String,
        val eventId: String?,
        val value: String,
    )

    private fun eventId(message: ConsumerRecord<String, String>): String? =
        message
            .headers()
            .lastHeader("event-id")
            ?.value()
            ?.decodeToString()

    /** Every message about the [transfer] that is on the topic now, repeats included. Tests share the topic. */
    private fun published(transfer: Transfer): List<ConsumerRecord<String, String>> =
        KafkaConsumer(
            mapOf<String, Any>(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers),
            StringDeserializer(),
            StringDeserializer(),
        ).use { consumer ->
            val partitions = consumer.listTopics()[TOPIC].orEmpty().map { TopicPartition(TOPIC, it.partition()) }
            consumer.assign(partitions)
            consumer.seekToBeginning(partitions)
            val ends = consumer.endOffsets(partitions)
            buildList {
                while (ends.any { (partition, end) -> consumer.position(partition) < end }) {
                    addAll(consumer.poll(Duration.ofMillis(100)))
                }
            }.filter { it.key() == transfer.id.value.toString() }
        }

    private fun completedTransfer(): Transfer =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-31T09:00:00Z"),
            ).complete()

    private companion object {
        const val TOPIC = "transfers.events"
        val NOW: Instant = Instant.parse("2026-12-31T10:15:30Z")
    }
}
