package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler

/**
 * Spring runs all tasks with a fixed delay on one thread. The relay has its own, because it waits while Kafka does not
 * answer, and the recovery job waits while the ledger does not (publish-transfer-events.md Rule 5).
 */
@Configuration(proxyBeanMethods = false)
internal class RelaySchedulingConfiguration {
    /** Not a default candidate, or Spring Boot would leave out its own scheduler, which runs everything else. */
    @Bean(OUTBOX_RELAY_SCHEDULER, defaultCandidate = false)
    fun outboxRelayScheduler(): TaskScheduler =
        SimpleAsyncTaskScheduler().apply {
            setVirtualThreads(true)
            setThreadNamePrefix("outbox-relay-")
        }
}

internal const val OUTBOX_RELAY_SCHEDULER = "outboxRelayScheduler"
