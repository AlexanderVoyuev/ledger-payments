package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedTransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class RecoverTransfersServiceTest {
    /** What happened, in order. */
    private val events = mutableListOf<String>()

    /** The ledger needs two seconds for each answer. */
    private var now = Instant.parse("2026-12-29T09:00:00Z")

    /** Only the ledger decides: without its answer a transfer stays pending, never rejected (send-transfer.md Q10). */
    @Test
    fun asksTheLedgerAgainAboutEveryDueTransferAndStoresItsAnswer() {
        val books = BookingResult.Booked(Instant.parse("2026-12-31T09:00:00Z"))
        val booked = requested().awaitLedger()
        val refused = requested().awaitLedger()
        val stillUnknown = requested().awaitLedger()
        val crashed = requested()
        val crashedAndUnknown = requested()
        val answers =
            mapOf(
                booked to books,
                refused to BookingResult.Refused(TransferRejection.InsufficientFunds),
                stillUnknown to BookingResult.Unknown,
                crashed to books,
                crashedAndUnknown to BookingResult.Unknown,
            )
        val stored = StoredTransfers(answers.keys)
        val outcome = TransferOutcome(stored, events = { _, _ -> }, ClockShowing { now })

        RecoverTransfersService(DueTransfers(answers.keys), Ledger(answers), outcome, ClockShowing { now }).recoverDue()

        stored.updated shouldBe
            listOf(
                booked.complete(),
                refused.reject(TransferRejection.InsufficientFunds),
                stillUnknown,
                crashed.complete(),
                crashedAndUnknown.awaitLedger(),
            )
        // Each one is taken when its turn comes, so its pause starts then, and only one is being asked about at a time.
        events.joinToString().replace(", take", "\ntake").lines() shouldBe
            listOf(
                "take at 09:00:00, ask, store",
                "take at 09:00:02, ask, store",
                "take at 09:00:04, ask, store",
                "take at 09:00:06, ask, store",
                "take at 09:00:08, ask, store",
                "take at 09:00:10",
            )
    }

    private fun requested() =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-29T08:58:00Z"),
            ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))

    private inner class DueTransfers(
        transfers: Collection<Transfer>,
    ) : UnfinishedTransferRepository {
        private val due = transfers.toMutableList()

        override fun takeNextDue(now: Instant): Transfer? {
            events += "take at ${now.toString().substring(11, 19)}"
            return due.removeFirstOrNull()
        }
    }

    /** Knows only the transfers exactly as they were stored: the same id, amount, fee and accounts. */
    private inner class Ledger(
        private val answers: Map<Transfer, BookingResult>,
    ) : LedgerClient {
        override fun book(transfer: Transfer): BookingResult {
            events += "ask"
            now += Duration.ofSeconds(2)
            return answers.getValue(transfer)
        }

        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = error("No customer is waiting")

        override fun findCustomerAccount(id: AccountId) = error("The accounts were checked before")

        override fun findFeeAccounts(currency: Currency) = error("The fee account was chosen before")

        override fun reverse(transfer: TransferId) = error("No transfer is reversed here")
    }

    private inner class StoredTransfers(
        private val due: Collection<Transfer>,
    ) : TransferRepository {
        val updated = mutableListOf<Transfer>()

        override fun add(transfer: Transfer) = error("The job creates no transfer")

        override fun update(transfer: Transfer) {
            events += "store"
            updated += transfer
        }

        override fun findById(id: TransferId) = error("Nobody looks a transfer up here")

        override fun findForUpdate(id: TransferId) = due.single { it.id == id }
    }
}
