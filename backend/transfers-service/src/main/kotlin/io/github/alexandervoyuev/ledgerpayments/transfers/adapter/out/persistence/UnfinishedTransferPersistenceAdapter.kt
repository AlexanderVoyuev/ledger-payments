package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedTransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.case_
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.select
import org.springframework.stereotype.Repository
import java.time.Duration
import java.time.Instant

/** One statement takes a transfer and sets its next time, so two jobs never ask the ledger about it at once. */
@Repository
internal class UnfinishedTransferPersistenceAdapter(
    private val jooq: DSLContext,
) : UnfinishedTransferRepository {
    private val attemptsMade = coalesce(TRANSFER.RECOVERY_ATTEMPTS, 0)

    override fun takeNextDue(now: Instant): Transfer? =
        jooq
            .update(TRANSFER)
            .set(TRANSFER.RECOVERY_ATTEMPTS, attemptsMade.plus(1))
            .set(TRANSFER.RECOVERY_DUE_AT, dueAgain(now))
            .where(
                TRANSFER.ID.eq(
                    select(TRANSFER.ID)
                        .from(TRANSFER)
                        .where(isDue(TransferState.Pending, now, RecoverySchedule.PENDING_DUE_AFTER))
                        .or(isDue(TransferState.Requested, now, RecoverySchedule.REQUESTED_DUE_AFTER))
                        // Not the oldest first: those the ledger never answers for would keep the job from the others.
                        .orderBy(coalesce(TRANSFER.RECOVERY_DUE_AT, TRANSFER.CREATED_AT))
                        .limit(1)
                        .forUpdate()
                        .skipLocked(),
                ),
            ).returning()
            .fetchOne()
            ?.let(::transferOf)

    private fun isDue(
        state: TransferState,
        now: Instant,
        firstAfter: Duration,
    ): Condition =
        TRANSFER.STATE
            .eq(nameOf(state))
            .and(
                TRANSFER.RECOVERY_DUE_AT
                    .le(now)
                    .or(TRANSFER.RECOVERY_DUE_AT.isNull.and(TRANSFER.CREATED_AT.le(now - firstAfter))),
            )

    private fun dueAgain(now: Instant): Field<Instant?> {
        val afterFirstAttempts: Map<Int?, Instant?> =
            RecoverySchedule.FIRST_PAUSES.withIndex().associate { (made, pause) -> made to now + pause }
        return case_(attemptsMade)
            .mapValues(afterFirstAttempts)
            .otherwise(now + RecoverySchedule.LONGEST_PAUSE)
    }
}
