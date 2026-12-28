package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** A transfer nobody may ask for, whatever the accounts are. It is never stored (send-transfer.md Q2). */
class InvalidTransferException(
    message: String,
) : RuntimeException(message)
