package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.scheduling

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.RecoverTransfersUseCase
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Finishes the transfers that the ledger has not answered for (send-transfer.md Rule 6, ADR 7). Every copy of the
 * service runs it, and each transfer goes to one of them.
 */
@Component
internal class RecoveryJob(
    private val transfers: RecoverTransfersUseCase,
) {
    /** A run that fails is logged by Spring and does not stop the next one. Its transfer is due again later. */
    @Scheduled(fixedDelay = 1000)
    fun recoverDueTransfers() = transfers.recoverDue()
}
