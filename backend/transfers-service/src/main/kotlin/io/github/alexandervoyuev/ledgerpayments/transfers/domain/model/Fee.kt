package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** What the bank charges for a transfer, in minor units of the transfer's currency (send-transfer.md Rule 4). */
data class Fee(
    val minor: Long,
) {
    init {
        require(minor >= 0) { "A fee is never negative" }
    }

    /**
     * None for a transfer that sends all of a [balance] that is at most this fee, so the customer can empty the account
     * and close it (send-transfer.md Q7).
     */
    fun chargedFor(
        amount: Money,
        balance: Money,
    ): Fee = if (amount == balance && balance.minor <= minor) Fee(0) else this
}
