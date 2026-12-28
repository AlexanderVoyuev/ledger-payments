package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** Why the ledger refused to book a transfer. Only these make it REJECTED (send-transfer.md Q2). */
sealed interface TransferRejection {
    data object InsufficientFunds : TransferRejection

    data object AccountClosed : TransferRejection

    data object CurrencyMismatch : TransferRejection
}
