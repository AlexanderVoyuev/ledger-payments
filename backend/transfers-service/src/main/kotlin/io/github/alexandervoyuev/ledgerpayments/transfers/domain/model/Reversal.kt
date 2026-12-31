package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Instant

/**
 * A bank officer's request to give the money of a [transfer] back, and what became of it. The transfer has a state of
 * its own, and stays completed until the ledger has booked the reversal (reverse-transfer.md Q6).
 *
 * @throws InvalidReversalException when the reason is blank, too long or contains a NUL character (Rule 7)
 */
data class Reversal(
    val id: ReversalId,
    val transfer: TransferId,
    val officer: OfficerId,
    val reason: String,
    val state: ReversalState,
    val requestedAt: Instant,
) {
    init {
        // Counted as a reader and the database count them: an emoji is one character.
        if (reason.isBlank() || reason.codePointCount(0, reason.length) > LONGEST_REASON) {
            throw InvalidReversalException(
                "A reversal needs a reason of 1 to $LONGEST_REASON characters, not only spaces",
            )
        }
        // PostgreSQL has no such character in a text.
        if ('\u0000' in reason) {
            throw InvalidReversalException("The reason of a reversal cannot contain a NUL character")
        }
    }

    /**
     * This reversal as it is now, for a request with the key that asked for it (reverse-transfer.md Rule 5).
     *
     * @throws IdempotencyKeyReusedException when the request is for another transfer, or gives another reason
     */
    fun answerRepeat(
        transfer: TransferId,
        reason: String,
    ): Reversal {
        val same = transfer == this.transfer && reason == this.reason
        return if (same) this else throw IdempotencyKeyReusedException()
    }

    fun complete(): Reversal = decide(ReversalState.Done)

    fun refuse(reason: ReversalRefusal): Reversal = decide(ReversalState.Refused(reason))

    private fun decide(outcome: ReversalState): Reversal {
        check(state == ReversalState.Pending) { "Reversal ${id.value} is already $state" }
        return copy(state = outcome)
    }

    companion object {
        private const val LONGEST_REASON = 500

        fun request(
            id: ReversalId,
            transfer: TransferId,
            officer: OfficerId,
            reason: String,
            at: Instant,
        ) = Reversal(id, transfer, officer, reason, ReversalState.Pending, at)
    }
}
