package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Instant

/**
 * A customer's request to send [amount], and what became of it. The money itself moves in `ledger-service`.
 *
 * The [fee] comes on top and goes to [feeAccount], one of the bank's own (send-transfer.md Rule 4).
 */
data class Transfer(
    val id: TransferId,
    val sender: CustomerId,
    val from: AccountId,
    val to: AccountId,
    val amount: Money,
    val fee: Fee,
    val state: TransferState,
    val createdAt: Instant,
    val feeAccount: AccountId? = null,
) {
    /** Before that nobody knows whether money moved, and a reversal is final (reverse-transfer.md Rule 2). */
    val isReversible get() = state == TransferState.Completed

    init {
        if (from == to) throw InvalidTransferException("The sender's and the receiver's account are the same")
        if (amount.minor <= 0) throw InvalidTransferException("The amount must be greater than zero")
        // The fee is taken off the limit, not added to the amount, which could overflow.
        if (amount.minor > MAX_DEBIT_MINOR - fee.minor) {
            throw InvalidTransferException("A transfer debits at most 1,000,000.00 with the fee")
        }
    }

    /**
     * With this [fee], to one of [feeAccounts], of which there must be at least one. Transfers spread over them by
     * their id, so that not every booking waits for the same account, and one transfer always gets the same account.
     */
    fun charged(
        fee: Fee,
        feeAccounts: List<AccountId>,
    ): Transfer = copy(fee = fee, feeAccount = feeAccounts[Math.floorMod(id.value.hashCode(), feeAccounts.size)])

    /**
     * This transfer as it is now, for a request with the key that created it (send-transfer.md Rule 5, Q9). The fee is
     * not compared: the bank sets it, not the request.
     *
     * @throws IdempotencyKeyReusedException when the request is for another transfer
     */
    fun answerRepeat(
        from: AccountId,
        to: AccountId,
        amount: Money,
    ): Transfer {
        val same = from == this.from && to == this.to && amount == this.amount
        return if (same) this else throw IdempotencyKeyReusedException()
    }

    fun complete() = moveTo(TransferState.Completed)

    fun reject(reason: TransferRejection) = moveTo(TransferState.Rejected(reason))

    /** Not a failure: the money may have moved (send-transfer.md Rule 6). */
    fun awaitLedger() = moveTo(TransferState.Pending)

    /** Only once the ledger has booked the reversal, which it did [at] this time (reverse-transfer.md Rule 3, Q13). */
    fun reverse(at: Instant): Transfer {
        check(isReversible) { "Transfer ${id.value} is $state, not completed" }
        return copy(state = TransferState.Reversed(at))
    }

    private fun moveTo(next: TransferState): Transfer =
        when (state) {
            TransferState.Requested, TransferState.Pending -> {
                copy(state = next)
            }

            TransferState.Completed, is TransferState.Rejected, is TransferState.Reversed -> {
                error("Transfer ${id.value} is already $state")
            }
        }

    companion object {
        /** 1,000,000.00 in either currency, fee included (send-transfer.md Q12). */
        private const val MAX_DEBIT_MINOR = 100_000_000L

        fun request(
            id: TransferId,
            sender: CustomerId,
            from: AccountId,
            to: AccountId,
            amount: Money,
            fee: Fee,
            at: Instant,
        ) = Transfer(id, sender, from, to, amount, fee, TransferState.Requested, at)
    }
}
