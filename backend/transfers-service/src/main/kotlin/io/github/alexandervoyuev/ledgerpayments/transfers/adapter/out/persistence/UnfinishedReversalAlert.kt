package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Tells the bank about reversals that the ledger has not answered for in an hour (reverse-transfer.md Rule 6). It names
 * their transfers, because a bank officer looks a reversal up by its transfer.
 */
@Component
internal class UnfinishedReversalAlert(
    jooq: DSLContext,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lateAnswers =
        LateAnswers(
            jooq,
            named = TRANSFER_REVERSAL.TRANSFER_ID,
            waitingSince = TRANSFER_REVERSAL.REQUESTED_AT,
            unfinished = TRANSFER_REVERSAL.STATE.eq(nameOf(ReversalState.Pending)),
        )

    /** At a fixed rate, for the same reason as [UnfinishedTransferAlert]. */
    @Scheduled(fixedRate = 60_000)
    fun checkForLateReversals() {
        lateAnswers.findNew(clock.instant())?.let { late ->
            log.error(
                "Reversals without an answer from the ledger for {} minutes: {}, their transfers, oldest first: {}",
                RecoverySchedule.ALERT_AFTER.toMinutes(),
                late.total,
                late.oldestFirst,
            )
        }
    }
}
