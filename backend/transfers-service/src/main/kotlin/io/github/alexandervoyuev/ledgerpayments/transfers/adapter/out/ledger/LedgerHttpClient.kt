package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.ledger

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

@Component
internal class LedgerHttpClient(
    private val ledger: LedgerApi,
    private val json: JsonMapper,
) : LedgerClient {
    private val knownFeeAccounts = ConcurrentHashMap<Currency, List<AccountId>>()

    override fun <T> answeringWithin(
        limit: Duration,
        ask: () -> T,
    ): T = TimeLimit.within(limit, ask)

    override fun findCustomerAccount(id: AccountId): CustomerAccount? =
        answerOrUnavailable {
            try {
                val account = ledger.customerAccount(id.value)
                CustomerAccount(id, CustomerId(account.ownerId), Money(account.availableBalanceMinor, account.currency))
            } catch (ex: RestClientResponseException) {
                // Any other 404 comes from a wrong address, not from the ledger.
                if (ex.isProblem(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND")) null else throw ex
            }
        }

    /**
     * Asks the ledger once per currency, because a migration sets these accounts up and they stay. Not with
     * `computeIfAbsent`: while the ledger hangs, every transfer would wait for the one before it.
     */
    override fun findFeeAccounts(currency: Currency): List<AccountId> =
        knownFeeAccounts[currency] ?: askForFeeAccounts(currency).also { knownFeeAccounts[currency] = it }

    override fun book(transfer: Transfer): BookingResult =
        try {
            ledger.book(transfer.id.value, BookingRequest.of(transfer))?.let { BookingResult.Booked(it.bookedAt) }
                ?: BookingResult.Unknown.also { logUndecided("booking", transfer.id, "it has no body") }
        } catch (ex: RestClientResponseException) {
            REJECTIONS.reasonIn(ex)?.let(BookingResult::Refused)
                ?: BookingResult.Unknown.also { logUndecided("booking", transfer.id, ex.message) }
        } catch (ex: RestClientException) {
            BookingResult.Unknown.also { logUndecided("booking", transfer.id, ex.message) }
        } catch (ex: OAuth2AuthorizationException) {
            BookingResult.Unknown.also { logUndecided("booking", transfer.id, ex.message) }
        }

    override fun reverse(transfer: TransferId): ReversalResult =
        try {
            ledger.reverse(transfer.value)?.let { ReversalResult.Reversed(it.bookedAt) }
                ?: ReversalResult.Unknown.also { logUndecided("reversal", transfer, "it has no body") }
        } catch (ex: RestClientResponseException) {
            val reason = REFUSED_REVERSALS.reasonIn(ex)
            if (reason == ReversalRefusal.NothingToReverse) {
                // Alerts the operator: only a completed transfer is reversed, so the two services disagree.
                log.error("The ledger knows no booking of the completed transfer {}", transfer.value)
            }
            reason?.let(ReversalResult::Refused)
                ?: ReversalResult.Unknown.also { logUndecided("reversal", transfer, ex.message) }
        } catch (ex: RestClientException) {
            ReversalResult.Unknown.also { logUndecided("reversal", transfer, ex.message) }
        } catch (ex: OAuth2AuthorizationException) {
            ReversalResult.Unknown.also { logUndecided("reversal", transfer, ex.message) }
        }

    private fun askForFeeAccounts(currency: Currency): List<AccountId> =
        answerOrUnavailable { ledger.bankAccounts("FEE", currency.name).items.map { AccountId(it.id) } }
            .ifEmpty { throw LedgerUnavailableException(NoSuchElementException("No FEE account in $currency")) }

    /** Before a booking is asked for, no answer means that there is no transfer (send-transfer.md Q13). */
    private fun <T> answerOrUnavailable(ask: () -> T): T =
        try {
            ask()
        } catch (ex: RestClientException) {
            throw LedgerUnavailableException(ex)
        } catch (ex: OAuth2AuthorizationException) {
            throw LedgerUnavailableException(ex)
        }

    /** Null when the answer is none of these refusals, so it decides nothing. */
    private fun <R> Map<String, R>.reasonIn(answer: RestClientResponseException): R? =
        entries.firstOrNull { answer.isProblem(HttpStatus.UNPROCESSABLE_CONTENT, it.key) }?.value

    private fun logUndecided(
        asked: String,
        transfer: TransferId,
        why: String?,
    ) = log.warn("The ledger gave no answer that decides the {} of transfer {}: {}", asked, transfer.value, why)

    private fun RestClientResponseException.isProblem(
        status: HttpStatus,
        code: String,
    ) = statusCode == status && codeOf(responseBodyAsByteArray) == code

    private fun codeOf(body: ByteArray): String? =
        try {
            json.readTree(body).path("code").asString(null)
        } catch (ex: JacksonException) {
            log.debug("The answer is not a problem of the ledger", ex)
            null
        }

    private companion object {
        val log = LoggerFactory.getLogger(LedgerHttpClient::class.java)

        val REJECTIONS =
            mapOf(
                "INSUFFICIENT_FUNDS" to TransferRejection.InsufficientFunds,
                "ACCOUNT_CLOSED" to TransferRejection.AccountClosed,
                "CURRENCY_MISMATCH" to TransferRejection.CurrencyMismatch,
            )

        val REFUSED_REVERSALS =
            mapOf(
                "INSUFFICIENT_FUNDS" to ReversalRefusal.InsufficientFunds,
                "ACCOUNT_CLOSED" to ReversalRefusal.AccountClosed,
                "ENTRY_NOT_FOUND" to ReversalRefusal.NothingToReverse,
            )
    }
}
