package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import java.time.Duration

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
}

sealed interface BookingResult {
    data object Booked : BookingResult

    /** Nothing was booked. */
    data class Refused(
        val reason: TransferRejection,
    ) : BookingResult

    /** No answer that decides the transfer. The money may have moved, so this is not a refusal (Rule 6). */
    data object Unknown : BookingResult
}
