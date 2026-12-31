package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Instant

/** What became of a transfer. Only the ledger's answer decides it. */
sealed interface TransferState {
    /** Stored, and the ledger is being asked. */
    data object Requested : TransferState

    /** The ledger was asked, and nobody knows its answer yet. */
    data object Pending : TransferState

    data object Completed : TransferState

    data class Rejected(
        val reason: TransferRejection,
    ) : TransferState

    /**
     * Completed first, and then the ledger gave the money back. Nothing follows.
     *
     * @property at when the ledger booked it (reverse-transfer.md Q13)
     */
    data class Reversed(
        val at: Instant,
    ) : TransferState
}
