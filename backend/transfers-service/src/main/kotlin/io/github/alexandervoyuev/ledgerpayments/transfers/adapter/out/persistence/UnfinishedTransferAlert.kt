package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/** Tells a bank officer about transfers that the ledger has not answered for in an hour (send-transfer.md Q10). */
@Component
internal class UnfinishedTransferAlert(
    jooq: DSLContext,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lateAnswers =
        LateAnswers(
            jooq,
            named = TRANSFER.ID,
            waitingSince = TRANSFER.CREATED_AT,
            unfinished = TRANSFER.STATE.`in`(nameOf(TransferState.Requested), nameOf(TransferState.Pending)),
        )

    /**
     * At a fixed rate, never with a fixed delay: Spring runs all fixed-delay tasks on one thread, and the recovery job
     * holds it while the ledger does not answer, which is when this alert is needed.
     */
    @Scheduled(fixedRate = 60_000)
    fun checkForLateTransfers() {
        lateAnswers.findNew(clock.instant())?.let { late ->
            log.error(
                "Transfers without an answer from the ledger for {} minutes: {}, oldest first: {}",
                RecoverySchedule.ALERT_AFTER.toMinutes(),
                late.total,
                late.oldestFirst,
            )
        }
    }
}
