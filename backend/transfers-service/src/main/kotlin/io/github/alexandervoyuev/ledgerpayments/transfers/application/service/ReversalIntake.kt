package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Takes in a new reversal: its key is claimed and the reversal stored, both or neither. A class of its own, as
 * [TransferIntake] is, because no transaction may be open while the ledger is asked.
 */
@Service
internal class ReversalIntake(
    private val requests: ReversalRequestRepository,
    private val reversals: ReversalRepository,
) {
    /** The key comes first, so that of two identical requests at once the second finds the key and is a repeat. */
    @Transactional
    fun store(
        reversal: Reversal,
        key: String,
    ): ReversalIntakeResult {
        val request = ReversalRequest(reversal.officer, key, reversal.id, reversal.requestedAt)
        return when {
            !requests.claim(request) -> ReversalIntakeResult.KeyTaken
            reversals.add(reversal) -> ReversalIntakeResult.Stored
            else -> ReversalIntakeResult.AnotherReversal.also { requests.release(request) }
        }
    }
}

internal sealed interface ReversalIntakeResult {
    data object Stored : ReversalIntakeResult

    /** The key belongs to an earlier request. Nothing was stored. */
    data object KeyTaken : ReversalIntakeResult

    /** Another reversal of the transfer is under way or done. Nothing was stored, and the key is still free. */
    data object AnotherReversal : ReversalIntakeResult
}
