package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.errors.TimeoutException
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.kafka.core.KafkaAdmin
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.Optional
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Every test has a broker of its own, so it starts without the topic, and nothing else creates or changes it. */
@Testcontainers
internal class TransferEventsTopicTest {
    @Container
    private val kafka =
        KafkaContainer(DockerImageName.parse("apache/kafka-native:4.4.0")).withStartupAttempts(2)

    private lateinit var connection: Map<String, Any>
    private lateinit var topic: TransferEventsTopic

    @BeforeEach
    fun createTopicSetup() {
        connection = mapOf(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers)
        topic = TransferEventsTopic(KafkaAdmin(connection))
    }

    /** Before the broker stops: an open client would go on looking for it, and write to the log of later tests. */
    @AfterEach
    fun closeClient() = topic.closeClient()

    /**
     * A topic that the broker created with its defaults loses its events after 7 days, and the outbox does not send
     * them again. The service takes that limit away (publish-transfer-events.md Q7). -1 is no limit.
     */
    @Test
    fun removesTheLimitOfATopicThatExistsAlready() {
        Admin.create(connection).use { admin ->
            val withKafkasDefaults = NewTopic(TOPIC, Optional.empty(), Optional.empty())
            admin.createTopics(listOf(withKafkasDefaults)).all().get(10, TimeUnit.SECONDS)
            admin.awaitLimits(millis = "604800000", bytes = "-1")

            topic.keepEventsWithoutALimit()

            admin.awaitLimits(millis = "-1", bytes = "-1")
        }
    }

    /**
     * Every admin client writes its whole configuration to the log, where the operator must notice the one line of the
     * alert (publish-transfer-events.md Q7). So the service keeps one client, which must still work after Kafka did not
     * answer.
     */
    @Test
    fun usesOneClientForEveryAttemptAlsoAfterKafkaWasDown() {
        val logger = LoggerFactory.getLogger("org.apache.kafka") as Logger
        val log = ListAppender<ILoggingEvent>()
        Admin.create(connection).use { admin ->
            log.start()
            logger.addAppender(log)
            try {
                setKafkaPaused(true)
                try {
                    shouldThrow<ExecutionException> { topic.keepEventsWithoutALimit() }
                        .cause
                        .shouldBeInstanceOf<TimeoutException>()
                } finally {
                    setKafkaPaused(false)
                }

                topic.keepEventsWithoutALimit()
                topic.keepEventsWithoutALimit()

                admin.awaitLimits(millis = "-1", bytes = "-1")
                log.list.count { it.formattedMessage.startsWith("AdminClientConfig values") } shouldBe 1
            } finally {
                logger.detachAppender(log)
            }
        }
    }

    /** Tries again until it is so: Podman closes an idle connection, and the next command on it fails. */
    private fun setKafkaPaused(paused: Boolean) {
        val docker = kafka.dockerClient
        val id = kafka.containerId

        fun isPaused() =
            docker
                .inspectContainerCmd(id)
                .exec()
                .state.paused
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().until {
            if (isPaused() != paused) {
                if (paused) docker.pauseContainerCmd(id).exec() else docker.unpauseContainerCmd(id).exec()
            }
            isPaused() == paused
        }
    }

    /** The broker reports a new setting a moment after it took it. */
    private fun Admin.awaitLimits(
        millis: String,
        bytes: String,
    ) = await().atMost(Duration.ofSeconds(10)).ignoreExceptions().untilAsserted {
        val topic = ConfigResource(ConfigResource.Type.TOPIC, TOPIC)
        val settings = describeConfigs(listOf(topic)).all().get(10, TimeUnit.SECONDS).getValue(topic)
        listOf("retention.ms", "retention.bytes").map { settings.get(it).value() } shouldBe listOf(millis, bytes)
    }

    private companion object {
        const val TOPIC = "transfers.events"
    }
}
