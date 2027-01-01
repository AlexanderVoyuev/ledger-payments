package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class RecoverReversalsServiceTest {
    /** What happened, in order. */
    private val events = mutableListOf<String>()

    /** The ledger needs two seconds for each answer. */
    private var now = Instant.parse("2026-12-30T09:00:00Z")

    /**
     * Only the ledger decides: without its answer a reversal stays pending. A transfer is reversed only when the ledger
     * has confirmed it, and stays as it is after a refusal (reverse-transfer.md Rule 6).
     */
    @Test
    fun asksTheLedgerAgainAboutEveryDueReversalAndStoresItsAnswer() {
        val (t1, t2, t3, t4) = List(4) { completed() }
        val confirmed = reversalOf(t1)
        val refused = reversalOf(t2)
        val stillUnknown = reversalOf(t3)
        val confirmedLast = reversalOf(t4)
        val answers =
            mapOf(
                t1.id to ReversalResult.Reversed(BOOKED_AT),
                t2.id to ReversalResult.Refused(ReversalRefusal.InsufficientFunds),
                t3.id to ReversalResult.Unknown,
                t4.id to ReversalResult.Reversed(BOOKED_AT),
            )
        val transfers = StoredTransfers(listOf(t1, t2, t3, t4))
        val due = listOf(confirmed, refused, stillUnknown, confirmedLast)
        val reversals = StoredReversals(due)
        val service =
            RecoverReversalsService(
                DueReversals(due),
                Ledger(answers),
                transfers,
                ReversalOutcome(reversals, transfers, events = { _, _ -> }),
                ClockShowing { now },
            )

        service.recoverDue()

        reversals.updated shouldBe
            listOf(
                confirmed.complete(),
                refused.refuse(ReversalRefusal.InsufficientFunds),
                confirmedLast.complete(),
            )
        transfers.updated shouldBe listOf(t1.reverse(BOOKED_AT), t4.reverse(BOOKED_AT))
        // Each one is taken when its turn comes, so its pause starts then, and only one is being asked about at a time.
        events.joinToString().replace(", take", "\ntake").lines() shouldBe
            listOf(
                "take at 09:00:00, ask, store reversal, store transfer",
                "take at 09:00:02, ask, store reversal",
                "take at 09:00:04, ask",
                "take at 09:00:06, ask, store reversal, store transfer",
                "take at 09:00:08",
            )
    }

    private fun reversalOf(transfer: Transfer) =
        Reversal.request(
            id = ReversalId(UUID.randomUUID()),
            transfer = transfer.id,
            officer = OfficerId(UUID.randomUUID()),
            reason = "Sent twice by mistake, customer called",
            at = Instant.parse("2026-12-30T08:59:00Z"),
        )

    private fun completed() =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-30T08:58:00Z"),
            ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
            .complete()

    private inner class DueReversals(
        reversals: List<Reversal>,
    ) : UnfinishedReversalRepository {
        private val due = reversals.toMutableList()

        override fun takeNextDue(now: Instant): Reversal? {
            events += "take at ${now.toString().substring(11, 19)}"
            return due.removeFirstOrNull()
        }
    }

    private inner class Ledger(
        private val answers: Map<TransferId, ReversalResult>,
    ) : LedgerClient {
        override fun reverse(transfer: TransferId): ReversalResult {
            events += "ask"
            now += Duration.ofSeconds(2)
            return answers.getValue(transfer)
        }

        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = error("No officer is waiting")

        override fun findCustomerAccount(id: AccountId) = error("The accounts were checked before")

        override fun findFeeAccounts(currency: Currency) = error("The fee account was chosen before")

        override fun book(transfer: Transfer) = error("The transfer was booked before")
    }

    private inner class StoredTransfers(
        private val stored: List<Transfer>,
    ) : TransferRepository {
        val updated = mutableListOf<Transfer>()

        override fun add(transfer: Transfer) = error("The job creates no transfer")

        override fun update(transfer: Transfer) {
            events += "store transfer"
            updated += transfer
        }

        override fun findById(id: TransferId) = stored.single { it.id == id }

        override fun findForUpdate(id: TransferId) = error("The transfer was decided before")
    }

    private inner class StoredReversals(
        private val stored: List<Reversal>,
    ) : ReversalRepository {
        val updated = mutableListOf<Reversal>()

        override fun add(reversal: Reversal) = error("The job creates no reversal")

        override fun update(reversal: Reversal) {
            events += "store reversal"
            updated += reversal
        }

        override fun findForUpdate(id: ReversalId) = stored.single { it.id == id }

        override fun findByTransfer(transfer: TransferId) = error("Nobody looks a reversal up here")
    }

    private companion object {
        /** Soon after the officer asked, so before the job learns of it (reverse-transfer.md Q13). */
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T08:59:01.123456Z")
    }
}
