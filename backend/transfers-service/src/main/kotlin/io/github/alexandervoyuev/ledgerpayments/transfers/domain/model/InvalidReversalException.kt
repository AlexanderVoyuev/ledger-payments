package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** A reversal nobody may ask for, whatever the transfer is. It is never stored (reverse-transfer.md Rule 7, Q5). */
class InvalidReversalException(
    message: String,
) : RuntimeException(message)
