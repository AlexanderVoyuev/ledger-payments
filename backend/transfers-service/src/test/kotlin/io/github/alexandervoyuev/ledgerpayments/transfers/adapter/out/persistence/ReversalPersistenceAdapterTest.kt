package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.TransferReversalRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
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
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@JooqTest
@Import(TestcontainersConfiguration::class, ReversalPersistenceAdapter::class, TransferPersistenceAdapter::class)
internal class ReversalPersistenceAdapterTest(
    @Autowired private val reversals: ReversalPersistenceAdapter,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val jooq: DSLContext,
    @Autowired private val transactions: TransactionTemplate,
) {
    /** Before the ledger is asked, so a crash leaves a trace of who asked and why (reverse-transfer.md Q6). */
    @Test
    fun storesAReversalAsPending() {
        val transfer = completedTransfer()
        val reversal = reversalOf(transfer)

        reversals.add(reversal)

        stored(transfer) shouldBe
            listOf(
                TransferReversalRecord(
                    id = reversal.id.value,
                    transferId = transfer.id.value,
                    officerId = reversal.officer.value,
                    reason = "Sent twice by mistake, customer called",
                    state = "PENDING",
                    requestedAt = Instant.parse("2026-12-30T09:00:00.123456Z"),
                ),
            )
    }

    /**
     * Each officer has a transaction of their own, and all of them are open before the first reversal is stored. There
     * are 8, because each one holds a connection, and the pool has 10 (reverse-transfer.md Rule 5).
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun storesOnlyOneOfSimultaneousReversalsOfATransfer() {
        val transfer = completedTransfer()
        val sameMoment = CyclicBarrier(8)
        val ask =
            Callable {
                transactions.execute {
                    val reversal = reversalOf(transfer)
                    sameMoment.await(10, TimeUnit.SECONDS)
                    reversal.id.value.takeIf { reversals.add(reversal) }
                }
            }

        try {
            val accepted =
                Executors.newVirtualThreadPerTaskExecutor().use { officers ->
                    officers.invokeAll(List(8) { ask }).mapNotNull { it.get(30, TimeUnit.SECONDS) }
                }

            accepted.size shouldBe 1
            stored(transfer).map { it.id } shouldBe accepted
        } finally {
            // It is committed, and must not be pending in another test.
            reversals.findByTransfer(transfer.id).forEach { reversals.update(it.complete()) }
        }
    }

    /**
     * An officer may have read the transfer as completed just before another officer's reversal of it was finished.
     * Then only the database still refuses the second one (reverse-transfer.md Rule 2, Q4).
     */
    @Test
    fun storesNoReversalOfATransferThatIsAlreadyReversed() {
        val transfer = completedTransfer()
        val done = reversalOf(transfer)
        reversals.add(done)
        reversals.update(done.complete())

        reversals.add(reversalOf(transfer)) shouldBe false

        reversals.findByTransfer(transfer.id) shouldBe listOf(done.complete())
    }

    /**
     * A refusal is not final, and the bank can see each one and why (reverse-transfer.md Rule 4, Q5). The reversal that
     * is asked for after them stands in the way of another one again.
     */
    @Test
    fun keepsEveryRefusedReversalAndStoresANewOne() {
        val transfer = completedTransfer()
        val refused =
            listOf(ReversalRefusal.InsufficientFunds, ReversalRefusal.AccountClosed, ReversalRefusal.NothingToReverse)
                .map { reason ->
                    val asked = reversalOf(transfer)
                    reversals.add(asked) shouldBe true
                    asked.refuse(reason).also(reversals::update)
                }
        val pending = reversalOf(transfer)

        reversals.add(pending) shouldBe true
        reversals.add(reversalOf(transfer)) shouldBe false

        reversals.findByTransfer(transfer.id) shouldContainExactlyInAnyOrder refused + pending
        stored(transfer).map { it.refusalReason } shouldContainExactlyInAnyOrder
            listOf("INSUFFICIENT_FUNDS", "ACCOUNT_CLOSED", "ENTRY_NOT_FOUND", null)
    }

    /** For the bank officer who looks the transfer up (reverse-transfer.md Rule 1). */
    @Test
    fun findsTheReversalsOfOneTransferAsTheyWereStored() {
        val pending = reversalOf(completedTransfer())
        val done = reversalOf(completedTransfer())
        reversals.add(pending)
        reversals.add(done)
        reversals.update(done.complete())

        reversals.findByTransfer(pending.transfer) shouldBe listOf(pending)
        reversals.findByTransfer(done.transfer) shouldBe listOf(done.complete())
        reversals.findByTransfer(completedTransfer().id) shouldBe emptyList()
    }

    /** By the time they were asked for, not by the order in which they were stored (reverse-transfer.md Q10). */
    @Test
    fun findsTheOldestReversalFirst() {
        val transfer = completedTransfer()
        val storedInThisOrder =
            listOf("11:00", "09:00", "10:00").map { time ->
                val asked = reversalOf(transfer).copy(requestedAt = Instant.parse("2026-12-30T$time:00Z"))
                reversals.add(asked)
                asked.refuse(ReversalRefusal.InsufficientFunds).also(reversals::update)
            }
        val (eleven, nine, ten) = storedInThisOrder

        reversals.findByTransfer(transfer.id) shouldBe listOf(nine, ten, eleven)
    }

    private fun stored(transfer: Transfer): List<TransferReversalRecord> =
        jooq.fetch(TRANSFER_REVERSAL, TRANSFER_REVERSAL.TRANSFER_ID.eq(transfer.id.value)).toList()

    private fun reversalOf(transfer: Transfer) =
        Reversal.request(
            id = ReversalId(UUID.randomUUID()),
            transfer = transfer.id,
            officer = OfficerId(UUID.randomUUID()),
            reason = "Sent twice by mistake, customer called",
            at = Instant.parse("2026-12-30T09:00:00.123456Z"),
        )

    private fun completedTransfer(): Transfer {
        val requested =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = Instant.parse("2026-12-28T09:00:00Z"),
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(requested)
        return requested.complete().also(transfers::update)
    }
}
