package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRequest
import java.time.Instant

/** The key store. Claim a key in the transaction that stores its reversal, so a retry finds both or neither. */
interface ReversalRequestRepository {
    /**
     * Claims the officer's key for [request], waiting for another request that is claiming it at the same moment. A
     * forgotten request with the same key is replaced.
     *
     * @return false when the key is still remembered, so it belongs to an earlier request
     */
    fun claim(request: ReversalRequest): Boolean

    /** Frees the key that [request] has just claimed, in the same transaction, because its reversal is not stored. */
    fun release(request: ReversalRequest)

    /** The reversal, as it is now, that the officer's [key] asked for. Null when the key is not remembered at [now]. */
    fun findReversal(
        officer: OfficerId,
        key: String,
        now: Instant,
    ): Reversal?
}
