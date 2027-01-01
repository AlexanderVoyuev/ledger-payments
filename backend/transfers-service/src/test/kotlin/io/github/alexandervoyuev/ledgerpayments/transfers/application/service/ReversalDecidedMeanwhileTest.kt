package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging.OutboxWriter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalRequestPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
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
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(
    TestcontainersConfiguration::class,
    TransferPersistenceAdapter::class,
    ReversalPersistenceAdapter::class,
    ReversalRequestPersistenceAdapter::class,
    ReversalIntake::class,
    OutboxWriter::class,
    ReversalOutcome::class,
)
// Every step is committed, as in the service, so the request finds what the recovery job has stored.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class ReversalDecidedMeanwhileTest(
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val reversals: ReversalPersistenceAdapter,
    @Autowired private val requests: ReversalRequestPersistenceAdapter,
    @Autowired private val intake: ReversalIntake,
    @Autowired private val outcome: ReversalOutcome,
) {
    /**
     * The officer's request is so slow that the recovery job stores an outcome first. The officer gets that one, and it
     * stays. In the last row the ledger contradicts it, which must never happen (reverse-transfer.md Q12).
     */
    @ParameterizedTest(name = "the job stored {0}, the ledger then {1} the request: {2}")
    @CsvSource(
        "reversed, confirms,          reversed",
        "refused,  refuses,           refused",
        "reversed, refuses,           reversed",
        "reversed, does not answer,   reversed",
        "refused,  does not answer,   refused",
        "refused,  confirms,          an error",
    )
    fun givesTheOfficerTheOutcomeThatWasStoredFirst(
        stored: String,
        answer: String,
        expected: String,
    ) {
        val t1 = completedTransfer()
        val ledger = SlowLedger(answerOf(answer), meanwhile = { storesFirst(stored, t1) })
        val reverse = { service(ledger).reverse(command(t1)) }

        when (expected) {
            "reversed" -> reverse() shouldBe ReverseTransferResult.Asked(t1.reverse(BOOKED_AT))
            "refused" -> reverse() shouldBe ReverseTransferResult.Refused(ReversalRefusal.AccountClosed)
            else -> shouldThrowExactly<IllegalStateException>(reverse)
        }

        assertKept(stored, t1)
    }

    /**
     * The other way round: the job has asked the ledger again, and the officer's request stores its outcome before the
     * job gets an answer. That outcome stays, and the job goes on, except when the ledger contradicts it
     * (reverse-transfer.md Q12).
     */
    @ParameterizedTest(name = "the request stored {0}, the ledger then {1} the job: {2}")
    @CsvSource(
        "reversed, confirms,          kept",
        "refused,  refuses,           kept",
        "reversed, refuses,           kept",
        "reversed, does not answer,   kept",
        "refused,  does not answer,   kept",
        "refused,  confirms,          an error",
    )
    fun keepsTheOutcomeThatTheOfficersRequestStoredFirst(
        stored: String,
        answer: String,
        expected: String,
    ) {
        val t1 = completedTransfer()
        val pending = pendingReversalOf(t1)
        val ledger = SlowLedger(answerOf(answer), meanwhile = { storesFirst(stored, t1) })
        val recover = { job(pending, ledger).recoverDue() }

        if (expected == "kept") recover() else shouldThrowExactly<IllegalStateException>(recover)

        assertKept(stored, t1)
    }

    private fun answerOf(name: String) =
        when (name) {
            "confirms" -> ReversalResult.Reversed(BOOKED_AT)
            "refuses" -> ReversalResult.Refused(ReversalRefusal.InsufficientFunds)
            else -> ReversalResult.Unknown
        }

    private fun assertKept(
        stored: String,
        transfer: Transfer,
    ) {
        val kept = reversals.findByTransfer(transfer.id).single()
        kept.state.toString() shouldBe if (stored == "reversed") "Done" else "Refused(reason=AccountClosed)"
        transfers.findById(transfer.id) shouldBe if (stored == "reversed") transfer.reverse(BOOKED_AT) else transfer
    }

    private fun pendingReversalOf(transfer: Transfer): Reversal {
        val pending =
            Reversal.request(
                id = ReversalId(UUID.randomUUID()),
                transfer = transfer.id,
                officer = OfficerId(UUID.randomUUID()),
                reason = "Sent twice by mistake, customer called",
                at = Instant.parse("2026-12-30T09:00:00Z"),
            )
        reversals.add(pending) shouldBe true
        return pending
    }

    /** Only [due] is due: other tests may have left pending reversals in the same database. */
    private fun job(
        due: Reversal,
        ledger: LedgerClient,
    ): RecoverReversalsService {
        val left = mutableListOf(due)
        val unfinished =
            object : UnfinishedReversalRepository {
                override fun takeNextDue(now: Instant) = left.removeFirstOrNull()
            }
        return RecoverReversalsService(unfinished, ledger, transfers, outcome, Clock.systemUTC())
    }

    /** This refusal has another reason than the ledger's answer that comes second, so a test can tell them apart. */
    private fun storesFirst(
        decision: String,
        transfer: Transfer,
    ) {
        val pending = reversals.findByTransfer(transfer.id).single()
        if (decision == "reversed") {
            outcome.store(pending.complete(), transfer, BOOKED_AT)
        } else {
            reversals.update(pending.refuse(ReversalRefusal.AccountClosed))
        }
    }

    private fun command(transfer: Transfer) =
        ReverseTransferCommand(
            transfer = transfer.id,
            officer = OfficerId(UUID.randomUUID()),
            reason = "Sent twice by mistake, customer called",
            key = UUID.randomUUID().toString(),
        )

    private fun service(ledger: LedgerClient) =
        ReverseTransferService(
            transfers,
            requests,
            intake,
            ledger,
            outcome,
            LedgerWait(atMost = Duration.ofMillis(1500), lookEvery = Duration.ofMillis(50)),
            Clock.fixed(Instant.parse("2026-12-30T09:00:00Z"), ZoneOffset.UTC),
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

    /** Something happens [meanwhile], before the caller gets its [answer]. */
    private class SlowLedger(
        private val answer: ReversalResult,
        private val meanwhile: () -> Unit,
    ) : LedgerClient {
        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = ask()

        override fun reverse(transfer: TransferId): ReversalResult {
            meanwhile()
            return answer
        }

        override fun findCustomerAccount(id: AccountId) = error("The accounts were checked before")

        override fun findFeeAccounts(currency: Currency) = error("The fee account was chosen before")

        override fun book(transfer: Transfer) = error("The transfer was booked before")
    }

    private companion object {
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T09:00:01.123456Z")
    }
}
