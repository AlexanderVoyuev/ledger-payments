package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`

interface RecoverReversalsUseCase {
    /**
     * Asks the ledger again about every pending reversal that is due, and stores its answer. A reversal without an
     * answer stays pending and is due again later: only the ledger decides it (reverse-transfer.md Rule 6).
     */
    fun recoverDue()
}
