package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** An amount in minor units, such as cents. How much a transfer may move is the rule of [Transfer]. */
data class Money(
    val minor: Long,
    val currency: Currency,
)
