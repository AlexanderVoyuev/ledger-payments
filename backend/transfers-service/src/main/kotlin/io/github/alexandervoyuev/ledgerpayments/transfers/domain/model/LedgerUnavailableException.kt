package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/**
 * The ledger did not say whose an account is or where a fee goes, so no booking was asked for and there is no transfer
 * (send-transfer.md Q13).
 */
class LedgerUnavailableException(
    cause: Exception,
) : RuntimeException("The ledger cannot be asked about an account right now", cause)
