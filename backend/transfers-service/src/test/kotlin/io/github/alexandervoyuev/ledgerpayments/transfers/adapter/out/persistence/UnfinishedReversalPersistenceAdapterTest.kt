package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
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
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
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
@Import(
    TestcontainersConfiguration::class,
    UnfinishedReversalPersistenceAdapter::class,
    ReversalPersistenceAdapter::class,
    TransferPersistenceAdapter::class,
)
internal class UnfinishedReversalPersistenceAdapterTest(
    @Autowired private val unfinished: UnfinishedReversalPersistenceAdapter,
    @Autowired private val reversals: ReversalPersistenceAdapter,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val transactions: TransactionTemplate,
) {
    /** All times are seconds after the officer asked. The pauses are as for transfers (reverse-transfer.md Rule 6). */
    @ParameterizedTest(name = "{0}, taken at {1}, now {2}: {3}")
    @CsvSource(
        // the officer's request may still be waiting for the ledger
        "PENDING, '',               4.999999,   not due",
        "PENDING, '',               5,          due",
        // decided
        "DONE,    '',               86400,      not due",
        "REFUSED, '',               86400,      not due",
        // the pauses grow from 10 seconds to a minute
        "PENDING, '5',              14.999999,  not due",
        "PENDING, '5',              15,         due",
        "PENDING, '5 15',           34.999999,  not due",
        "PENDING, '5 15',           35,         due",
        "PENDING, '5 15 35',        74.999999,  not due",
        "PENDING, '5 15 35',        75,         due",
        "PENDING, '5 15 35 75',     134.999999, not due",
        "PENDING, '5 15 35 75',     135,        due",
        "PENDING, '5 15 35 75 135', 194.999999, not due",
        "PENDING, '5 15 35 75 135', 195,        due",
    )
    fun takesAReversalOnlyWhenItIsDue(
        state: String,
        takenAt: String,
        now: String,
        outcome: String,
    ) {
        val reversal = stored(state)
        takenAt.split(" ").filter(String::isNotEmpty).forEach { unfinished.takeNextDue(after(it)) shouldBe reversal }

        unfinished.takeNextDue(after(now)) shouldBe if (outcome == "due") reversal else null
    }

    /** Or older reversals that the ledger never answers for would keep the job from the newer ones. */
    @Test
    fun takesTheReversalThatHasWaitedLongestForItsTurn() {
        val older = stored("PENDING")
        unfinished.takeNextDue(after("5")) shouldBe older
        val newer = stored("PENDING", requestedAt = after("2"))

        unfinished.takeNextDue(after("15")) shouldBe newer
        unfinished.takeNextDue(after("15")) shouldBe older
    }

    /** All 8 are still taking when the last one starts, so a job that waited for another would never finish. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun givesEveryReversalToOneOfSimultaneousJobs() {
        val due = List(5) { stored("PENDING") }
        val sameMoment = CyclicBarrier(8)
        val take =
            Callable {
                transactions.execute {
                    sameMoment.await(10, TimeUnit.SECONDS)
                    unfinished.takeNextDue(after("5")).also { sameMoment.await(10, TimeUnit.SECONDS) }
                }
            }

        try {
            val taken =
                Executors.newVirtualThreadPerTaskExecutor().use { jobs ->
                    jobs.invokeAll(List(8) { take }).mapNotNull { it.get(30, TimeUnit.SECONDS) }
                }
            taken shouldContainExactlyInAnyOrder due
        } finally {
            // They are committed, and must not be due in another test.
            due.forEach { reversals.update(it.complete()) }
        }
    }

    private fun stored(
        state: String,
        requestedAt: Instant = NINE,
    ): Reversal {
        val pending =
            Reversal.request(
                id = ReversalId(UUID.randomUUID()),
                transfer = completedTransfer(),
                officer = OfficerId(UUID.randomUUID()),
                reason = "Sent twice by mistake, customer called",
                at = requestedAt,
            )
        reversals.add(pending) shouldBe true
        val now =
            when (state) {
                "PENDING" -> return pending
                "DONE" -> pending.complete()
                "REFUSED" -> pending.refuse(ReversalRefusal.InsufficientFunds)
                else -> error(state)
            }
        reversals.update(now)
        return now
    }

    private fun completedTransfer(): TransferId {
        val transfer =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = NINE,
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(transfer)
        transfers.update(transfer.complete())
        return transfer.id
    }

    private fun after(seconds: String): Instant =
        NINE.plusNanos(seconds.toBigDecimal().movePointRight(9).longValueExact())

    private companion object {
        val NINE: Instant = Instant.parse("2026-12-30T09:00:00.123456Z")
    }
}
