package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.select
import org.springframework.stereotype.Repository
import java.time.Instant

/** Takes a reversal in one statement, as [UnfinishedTransferPersistenceAdapter] takes a transfer. */
@Repository
internal class UnfinishedReversalPersistenceAdapter(
    private val jooq: DSLContext,
) : UnfinishedReversalRepository {
    override fun takeNextDue(now: Instant): Reversal? =
        jooq
            .update(TRANSFER_REVERSAL)
            .set(TRANSFER_REVERSAL.RECOVERY_ATTEMPTS, attemptsMade(TRANSFER_REVERSAL.RECOVERY_ATTEMPTS).plus(1))
            .set(TRANSFER_REVERSAL.RECOVERY_DUE_AT, dueAgain(TRANSFER_REVERSAL.RECOVERY_ATTEMPTS, now))
            .where(
                TRANSFER_REVERSAL.ID.eq(
                    select(TRANSFER_REVERSAL.ID)
                        .from(TRANSFER_REVERSAL)
                        .where(TRANSFER_REVERSAL.STATE.eq(nameOf(ReversalState.Pending)))
                        .and(isDue(now))
                        // Not the oldest first, for the same reason as for transfers.
                        .orderBy(coalesce(TRANSFER_REVERSAL.RECOVERY_DUE_AT, TRANSFER_REVERSAL.REQUESTED_AT))
                        .limit(1)
                        .forUpdate()
                        .skipLocked(),
                ),
            ).returning()
            .fetchOne()
            ?.let(::reversalOf)

    private fun isDue(now: Instant) =
        TRANSFER_REVERSAL.RECOVERY_DUE_AT
            .le(now)
            .or(
                TRANSFER_REVERSAL.RECOVERY_DUE_AT.isNull
                    .and(TRANSFER_REVERSAL.REQUESTED_AT.le(now - RecoverySchedule.PENDING_DUE_AFTER)),
            )
}
