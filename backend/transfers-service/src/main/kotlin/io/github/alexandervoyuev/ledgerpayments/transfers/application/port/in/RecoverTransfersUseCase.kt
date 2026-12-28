package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`

interface RecoverTransfersUseCase {
    /**
     * Asks the ledger again about every unfinished transfer that is due, and stores its answer. A transfer without an
     * answer stays pending and is due again later: only the ledger decides it (send-transfer.md Rule 6, Q10).
     */
    fun recoverDue()
}
