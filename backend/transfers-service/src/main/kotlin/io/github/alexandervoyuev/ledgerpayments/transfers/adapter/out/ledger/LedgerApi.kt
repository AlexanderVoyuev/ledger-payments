package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.ledger

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange
import org.springframework.web.service.annotation.PostExchange
import java.time.Instant
import java.util.UUID

/** The part of `docs/api/ledger-service.yaml` that this service uses. */
internal interface LedgerApi {
    @GetExchange("/internal/customer-accounts/{id}")
    fun customerAccount(
        @PathVariable id: UUID,
    ): CustomerAccountResponse

    @GetExchange("/internal/accounts")
    fun bankAccounts(
        @RequestParam kind: String,
        @RequestParam currency: String,
    ): BankAccountsResponse

    /** Null when the answer has no body, which the ledger never sends. */
    @PostExchange("/internal/bookings")
    fun book(
        @RequestHeader("Idempotency-Key") requestId: UUID,
        @RequestBody booking: BookingRequest,
    ): BookedEntryResponse?

    /**
     * Sends no body: the ledger builds the mirror of the booking itself (reverse-journal-entry.md Q1). Null as for
     * [book].
     */
    @PostExchange("/internal/reversals")
    fun reverse(
        @RequestHeader("Idempotency-Key") transferId: UUID,
    ): BookedEntryResponse?
}

internal data class CustomerAccountResponse(
    val ownerId: UUID,
    val currency: Currency,
    val availableBalanceMinor: Long,
)

internal data class BankAccountsResponse(
    val items: List<Item>,
) {
    data class Item(
        val id: UUID,
    )
}

internal data class BookedEntryResponse(
    val bookedAt: Instant,
)

internal data class BookingRequest(
    val kind: String,
    val postings: List<PostingRequest>,
) {
    companion object {
        /** Always in this order: the ledger takes the same postings in another order for another booking (its Q19). */
        fun of(transfer: Transfer): BookingRequest {
            val (minor, currency) = transfer.amount
            val debitMinor = Math.addExact(minor, transfer.fee.minor)
            return BookingRequest(
                kind = "TRANSFER",
                postings =
                    listOfNotNull(
                        PostingRequest(transfer.from.value, -debitMinor, currency.name),
                        PostingRequest(transfer.to.value, minor, currency.name),
                        feePostingOf(transfer),
                    ),
            )
        }

        /** None for a fee of zero: the ledger refuses a posting that moves no money (book-journal-entry.md Rule 1). */
        private fun feePostingOf(transfer: Transfer): PostingRequest? {
            if (transfer.fee.minor == 0L) return null
            val account = checkNotNull(transfer.feeAccount) { "No account for the fee of ${transfer.id.value}" }
            return PostingRequest(account.value, transfer.fee.minor, transfer.amount.currency.name)
        }
    }
}

/** Below zero for the account that pays. */
internal data class PostingRequest(
    val accountId: UUID,
    val amountMinor: Long,
    val currency: String,
)
