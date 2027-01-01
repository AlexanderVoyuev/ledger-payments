package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import java.time.Duration
import java.time.Instant

/** `ledger-service`, the only place where money moves. Never call it with a database transaction open. */
interface LedgerClient {
    /**
     * Gives everything that [ask] asks the ledger one [limit] together (send-transfer.md Q16). A question that is not
     * answered by then has no answer: see the methods below.
     */
    fun <T> answeringWithin(
        limit: Duration,
        ask: () -> T,
    ): T

    /**
     * Null when there is no such account, or it is one of the bank's own: the two look the same.
     *
     * @throws LedgerUnavailableException when the ledger does not answer
     */
    fun findCustomerAccount(id: AccountId): CustomerAccount?

    /**
     * The bank's own accounts that a fee in [currency] can go to, at least one.
     *
     * @throws LedgerUnavailableException when the ledger does not name any
     */
    fun findFeeAccounts(currency: Currency): List<AccountId>

    /** Asks for the booking of [transfer]. Safe to repeat: the ledger books a transfer once. */
    fun book(transfer: Transfer): BookingResult

    /** Asks for the money of a booked transfer to be given back. Safe to repeat: the ledger reverses it once. */
    fun reverse(transfer: TransferId): ReversalResult
}

sealed interface BookingResult {
    /** @property at when the ledger booked it, however late its answer comes (publish-transfer-events.md Q5) */
    data class Booked(
        val at: Instant,
    ) : BookingResult

    /** Nothing was booked. */
    data class Refused(
        val reason: TransferRejection,
    ) : BookingResult

    /** No answer that decides the transfer. The money may have moved, so this is not a refusal (Rule 6). */
    data object Unknown : BookingResult
}

sealed interface ReversalResult {
    /** @property at when the ledger booked it, however late its answer comes (reverse-transfer.md Q13) */
    data class Reversed(
        val at: Instant,
    ) : ReversalResult

    /** Nothing was given back. */
    data class Refused(
        val reason: ReversalRefusal,
    ) : ReversalResult

    /** No answer that decides the reversal. The money may be back already (reverse-transfer.md Rule 6). */
    data object Unknown : ReversalResult
}
