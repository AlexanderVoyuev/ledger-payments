package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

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
}
