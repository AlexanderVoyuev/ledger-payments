package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRequest
import java.time.Instant

/** The key store. Claim a key in the transaction that stores its transfer, so a retry finds both or neither. */
interface TransferRequestRepository {
    /**
     * Claims the customer's key for [request], waiting for another request that is claiming it at the same moment. A
     * forgotten request with the same key is replaced.
     *
     * @return false when the key is still remembered, so it belongs to an earlier request
     */
    fun claim(request: TransferRequest): Boolean

    /** The transfer, as it is now, that the customer's [key] created. Null when the key is not remembered at [now]. */
    fun findTransfer(
        customer: CustomerId,
        key: String,
        now: Instant,
    ): Transfer?
}
