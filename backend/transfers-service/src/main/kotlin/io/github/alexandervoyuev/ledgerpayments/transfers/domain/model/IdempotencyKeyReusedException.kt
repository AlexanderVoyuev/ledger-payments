package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** The customer already used this key for another transfer; nothing is sent (send-transfer.md Rule 5). */
class IdempotencyKeyReusedException : RuntimeException("This Idempotency-Key was already used for another request")
