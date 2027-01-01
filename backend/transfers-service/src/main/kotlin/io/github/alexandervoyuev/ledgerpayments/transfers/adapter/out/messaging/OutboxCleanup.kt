package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import org.jooq.DSLContext
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/** Keeps the outbox small: it is a queue, and the transfer is the record (publish-transfer-events.md Rule 6). */
@Component
internal class OutboxCleanup(
    private val jooq: DSLContext,
    private val clock: Clock,
) {
    /**
     * An unpublished event has no `published_at`, so it never matches, however old it is. At a fixed rate, for the same
     * reason as [OutboxAlert].
     */
    @Scheduled(fixedRate = 10_000)
    fun removeOldPublishedEvents() {
        jooq
            .deleteFrom(OUTBOX_EVENT)
            .where(OUTBOX_EVENT.PUBLISHED_AT.lt(clock.instant() - KEPT_AFTER_PUBLISHING))
            .execute()
    }

    private companion object {
        val KEPT_AFTER_PUBLISHING: Duration = Duration.ofDays(7)
    }
}
