package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import jakarta.annotation.PreDestroy
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.AlterConfigOp
import org.apache.kafka.clients.admin.ConfigEntry
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.config.TopicConfig
import org.apache.kafka.common.errors.TopicExistsException
import org.springframework.kafka.core.KafkaAdmin
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.Optional
import java.util.concurrent.ExecutionException

/** The topic `transfers.events`, which keeps its events without a limit (publish-transfer-events.md Q7). */
@Component
internal class TransferEventsTopic(
    private val kafka: KafkaAdmin,
) {
    /**
     * One client for all attempts, because each new one writes its whole configuration to the log. Opened by the first
     * attempt and not with the service, which must also start while Kafka's address is unknown.
     */
    private val client =
        lazy {
            val timeouts =
                listOf(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG)
            Admin.create(kafka.configurationProperties + timeouts.associateWith { TIMEOUT_MILLIS })
        }

    /**
     * On a schedule, so a Kafka that is down stops neither the start of the service nor its transfers. Every minute,
     * also after it worked: the broker creates a missing topic with its defaults for the relay's next event, and its
     * events would be gone after 7 days.
     */
    @Scheduled(fixedRate = 60_000)
    fun keepEventsWithoutALimit() {
        val admin = client.value
        createIfMissing(admin)
        val withoutALimit =
            listOf(TopicConfig.RETENTION_MS_CONFIG, TopicConfig.RETENTION_BYTES_CONFIG)
                .map { AlterConfigOp(ConfigEntry(it, NO_LIMIT), AlterConfigOp.OpType.SET) }
        val topic = ConfigResource(ConfigResource.Type.TOPIC, NAME)
        admin.incrementalAlterConfigs(mapOf(topic to withoutALimit)).all().get()
    }

    @PreDestroy
    fun closeClient() {
        if (client.isInitialized()) client.value.close(Duration.ZERO)
    }

    /** With the broker's own number of partitions and copies. */
    private fun createIfMissing(admin: Admin) {
        try {
            admin.createTopics(listOf(NewTopic(NAME, Optional.empty(), Optional.empty()))).all().get()
        } catch (ex: ExecutionException) {
            if (ex.cause !is TopicExistsException) throw ex
        }
    }

    companion object {
        const val NAME = "transfers.events"
        private const val NO_LIMIT = "-1"
        private const val TIMEOUT_MILLIS = 10_000
    }
}
