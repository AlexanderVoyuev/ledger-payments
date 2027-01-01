package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import java.time.Instant

fun interface TransferEventPublisher {
    /**
     * Has it published how the transfer ended, if and only if the caller's transaction commits
     * (publish-transfer-events.md Rule 1). Call it while the transaction holds the transfer's lock, so its events keep
     * their order (Rule 3).
     *
     * @param at when the ledger booked the transfer or its reversal, or when its refusal was stored (Rule 2, Q5)
     */
    fun publish(
        transfer: Transfer,
        at: Instant,
    )
}
