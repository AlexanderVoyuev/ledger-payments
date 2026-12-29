package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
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
    UnfinishedTransferPersistenceAdapter::class,
    TransferPersistenceAdapter::class,
)
internal class UnfinishedTransferPersistenceAdapterTest(
    @Autowired private val unfinished: UnfinishedTransferPersistenceAdapter,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val transactions: TransactionTemplate,
) {
    /** All times are seconds after the transfer was created (ADR 7, "Recovery job"). */
    @ParameterizedTest(name = "{0}, taken at {1}, now {2}: {3}")
    @CsvSource(
        // a customer's request may still be waiting for the ledger
        "PENDING,   '',               4.999999,   not due",
        "PENDING,   '',               5,          due",
        "REQUESTED, '',               59.999999,  not due",
        "REQUESTED, '',               60,         due",
        // finished
        "COMPLETED, '',               86400,      not due",
        "REJECTED,  '',               86400,      not due",
        // the pauses grow from 10 seconds to a minute
        "PENDING,   '5',              14.999999,  not due",
        "PENDING,   '5',              15,         due",
        "PENDING,   '5 15',           34.999999,  not due",
        "PENDING,   '5 15',           35,         due",
        "PENDING,   '5 15 35',        74.999999,  not due",
        "PENDING,   '5 15 35',        75,         due",
        "PENDING,   '5 15 35 75',     134.999999, not due",
        "PENDING,   '5 15 35 75',     135,        due",
        "PENDING,   '5 15 35 75 135', 194.999999, not due",
        "PENDING,   '5 15 35 75 135', 195,        due",
        "REQUESTED, '60',             69.999999,  not due",
        "REQUESTED, '60',             70,         due",
    )
    fun takesATransferOnlyWhenItIsDue(
        state: String,
        takenAt: String,
        now: String,
        outcome: String,
    ) {
        val transfer = stored(state)
        takenAt.split(" ").filter(String::isNotEmpty).forEach { unfinished.takeNextDue(after(it)) shouldBe transfer }

        unfinished.takeNextDue(after(now)) shouldBe if (outcome == "due") transfer else null
    }

    /** Or older transfers that the ledger never answers for would keep the job from the newer ones. */
    @Test
    fun takesTheTransferThatHasWaitedLongestForItsTurn() {
        val older = stored("PENDING")
        unfinished.takeNextDue(after("5")) shouldBe older
        val newer = stored("PENDING", createdAt = after("2"))

        unfinished.takeNextDue(after("15")) shouldBe newer
        unfinished.takeNextDue(after("15")) shouldBe older
    }

    /** All 8 are still taking when the last one starts, so a job that waited for another would never finish. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun givesEveryTransferToOneOfSimultaneousJobs() {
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
            due.forEach { transfers.update(it.complete()) }
        }
    }

    private fun stored(
        state: String,
        createdAt: Instant = NINE,
    ): Transfer {
        val requested =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = createdAt,
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(requested)
        val now =
            when (state) {
                "REQUESTED" -> return requested
                "PENDING" -> requested.awaitLedger()
                "COMPLETED" -> requested.complete()
                "REJECTED" -> requested.reject(TransferRejection.InsufficientFunds)
                else -> error(state)
            }
        transfers.update(now)
        return now
    }

    private fun after(seconds: String): Instant =
        NINE.plusNanos(seconds.toBigDecimal().movePointRight(9).longValueExact())

    private companion object {
        val NINE: Instant = Instant.parse("2026-12-29T09:00:00.123456Z")
    }
}
