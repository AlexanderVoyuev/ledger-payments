package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Instant

/**
 * A bank officer's request to reverse a transfer, remembered by its request key (the idempotency key), with the
 * [reversal] it asked for. A key belongs to one officer: two officers may send the same one (reverse-transfer.md
 * Rule 5).
 */
data class ReversalRequest(
    val officer: OfficerId,
    val key: String,
    val reversal: ReversalId,
    val receivedAt: Instant,
)
