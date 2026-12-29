package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Duration
import java.time.Instant

/**
 * A customer's request to send money, remembered by its request key (the idempotency key), with the transfer it
 * created. A key belongs to one customer: two customers may send the same one (send-transfer.md Rule 5).
 */
data class TransferRequest(
    val customer: CustomerId,
    val key: String,
    val transfer: TransferId,
    val receivedAt: Instant,
) {
    companion object {
        private val REMEMBERED_FOR = Duration.ofHours(24)

        /** At [now], a request is remembered only if it was received after the returned moment. */
        fun rememberedAfter(now: Instant): Instant = now.minus(REMEMBERED_FOR)
    }
}
