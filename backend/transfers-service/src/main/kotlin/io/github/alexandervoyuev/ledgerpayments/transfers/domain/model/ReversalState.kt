package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** What became of a reversal. Only the ledger's answer decides it. */
sealed interface ReversalState {
    /** Stored, and nobody knows the ledger's answer yet. */
    data object Pending : ReversalState

    /** The ledger gave the money back. */
    data object Done : ReversalState

    /** The ledger gave nothing back. The transfer stays completed, and a new reversal may be asked for. */
    data class Refused(
        val reason: ReversalRefusal,
    ) : ReversalState
}
