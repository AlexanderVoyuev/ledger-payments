package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountNotFoundException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.IdempotencyKeyReusedException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.InvalidTransferException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer

interface SendTransferUseCase {
    /**
     * The transfer as it is now: completed, rejected, or pending while nobody knows whether it was booked. A repeat of
     * an earlier request gets the transfer of that request, and the ledger is not asked.
     *
     * @throws InvalidTransferException when nobody may ask for this transfer; the ledger is not asked
     * @throws IdempotencyKeyReusedException when the customer already used the key for another transfer
     * @throws AccountNotFoundException when [SendTransferCommand.from] is not the sender's account, or
     * [SendTransferCommand.to] is not a customer's; no transfer is stored
     * @throws LedgerUnavailableException when the accounts cannot be checked; no transfer is stored
     */
    fun send(command: SendTransferCommand): SendTransferResult
}

/** The answer to a request to send money: a new transfer, or the one that an earlier request with this key created. */
sealed interface SendTransferResult {
    val transfer: Transfer

    data class Sent(
        override val transfer: Transfer,
    ) : SendTransferResult

    /** A repeat: nothing new was sent, and the transfer is as it is now (send-transfer.md Q9). */
    data class Replayed(
        override val transfer: Transfer,
    ) : SendTransferResult
}

/** @property key the request key, which the customer sends again on every retry (send-transfer.md Rule 5) */
data class SendTransferCommand(
    val sender: CustomerId,
    val from: AccountId,
    val to: AccountId,
    val amount: Money,
    val key: String,
)
