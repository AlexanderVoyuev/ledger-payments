package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import org.jooq.DSLContext
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.min
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/** Tells the operator that events are not being published (publish-transfer-events.md Q7), as in `ledger-service`. */
@Component
internal class OutboxAlert(
    private val jooq: DSLContext,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Two checks can overlap when the database is slow; only the one that changes this writes a line. */
    private val alerted = AtomicBoolean()

    /** At a fixed rate, never with a fixed delay: the recovery job can hold the one thread of all fixed-delay tasks. */
    @Scheduled(fixedRate = 5_000)
    fun checkOldestWaitingEvent() {
        val (events, oldestStoredAt) =
            jooq
                .select(count(), min(OUTBOX_EVENT.STORED_AT))
                .from(OUTBOX_EVENT)
                .where(OUTBOX_EVENT.PUBLISHED_AT.isNull)
                .fetchSingle()
        val waited = oldestStoredAt?.let { Duration.between(it, clock.instant()) } ?: Duration.ZERO
        val late = waited >= LIMIT
        if (late && alerted.compareAndSet(false, true)) {
            log.error(
                "The oldest unpublished event of transfers.events has waited {} minutes, and {} events are waiting",
                waited.toMinutes(),
                events,
            )
        }
        // Not "nothing waits": with steady transfers some event always does, and a second outage would raise no alert.
        if (!late && alerted.compareAndSet(true, false)) {
            log.info("No event of transfers.events has waited {} minutes any more", LIMIT.toMinutes())
        }
    }

    private companion object {
        val LIMIT: Duration = Duration.ofMinutes(5)
    }
}
