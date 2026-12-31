package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.scheduling

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.RecoverReversalsUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.RecoverTransfersUseCase
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Finishes the transfers and the reversals that the ledger has not answered for (send-transfer.md Rule 6, ADR 7;
 * reverse-transfer.md Rule 6). Every copy of the service runs it, and each transfer or reversal goes to one of them.
 */
@Component
internal class RecoveryJob(
    private val transfers: RecoverTransfersUseCase,
    private val reversals: RecoverReversalsUseCase,
) {
    /** A run that fails is logged by Spring and does not stop the next one. Its transfer is due again later. */
    @Scheduled(fixedDelay = 1000)
    fun recoverDueTransfers() = transfers.recoverDue()

    /** On its own, so a failed run of the transfers does not keep the reversals waiting. */
    @Scheduled(fixedDelay = 1000)
    fun recoverDueReversals() = reversals.recoverDue()
}
