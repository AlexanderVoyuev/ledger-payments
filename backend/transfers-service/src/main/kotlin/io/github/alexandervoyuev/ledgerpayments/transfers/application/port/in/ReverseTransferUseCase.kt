package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.InvalidReversalException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId

interface ReverseTransferUseCase {
    /**
     * @throws InvalidReversalException when the reason is blank, too long or contains a NUL character. Then nothing is
     * stored, and the key is not used up
     */
    fun reverse(command: ReverseTransferCommand): ReverseTransferResult
}

/** The answer to a bank officer. Only for [Asked] and [Refused] was the request stored, and the ledger asked. */
sealed interface ReverseTransferResult {
    /** For a repeat of an earlier request: this is what became of that one, and nothing was done now (Rule 5). */
    val repeated: Boolean get() = false

    /**
     * @property transfer as it is now: reversed, or still completed while nobody knows whether the ledger has given the
     * money back (reverse-transfer.md Rule 6)
     */
    data class Asked(
        val transfer: Transfer,
        override val repeated: Boolean = false,
    ) : ReverseTransferResult

    /** The ledger gave nothing back, so the transfer stayed completed (reverse-transfer.md Rule 4). */
    data class Refused(
        val reason: ReversalRefusal,
        override val repeated: Boolean = false,
    ) : ReverseTransferResult

    /**
     * The transfer is not completed: not yet, or not any more (reverse-transfer.md Rule 2). Or another reversal of it
     * is under way (Rule 6).
     */
    data object NotReversible : ReverseTransferResult

    data object NotFound : ReverseTransferResult
}

data class ReverseTransferCommand(
    val transfer: TransferId,
    val officer: OfficerId,
    val reason: String,
    val key: String,
)
