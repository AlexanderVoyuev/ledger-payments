package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** Why the ledger refused to give the money of a transfer back (reverse-transfer.md Rule 4). */
sealed interface ReversalRefusal {
    /** The receiver no longer holds the amount. */
    data object InsufficientFunds : ReversalRefusal

    data object AccountClosed : ReversalRefusal

    /** The ledger never booked the transfer. For a completed one that must never happen. */
    data object NothingToReverse : ReversalRefusal
}
