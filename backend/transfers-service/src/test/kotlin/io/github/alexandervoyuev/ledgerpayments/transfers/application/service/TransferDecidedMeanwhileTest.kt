package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging.OutboxWriter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferRequestPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedTransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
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

/** A customer's request and the recovery job can both get the ledger's answer (publish-transfer-events.md Rule 1). */
@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(
    TestcontainersConfiguration::class,
    TransferPersistenceAdapter::class,
    TransferRequestPersistenceAdapter::class,
    TransferIntake::class,
    OutboxWriter::class,
    TransferOutcome::class,
)
// Every step is committed, as in the service, so the request finds what the recovery job has stored.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class TransferDecidedMeanwhileTest(
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val requests: TransferRequestPersistenceAdapter,
    @Autowired private val intake: TransferIntake,
    @Autowired private val outcome: TransferOutcome,
) {
    private val anna = CustomerId(UUID.randomUUID())
    private val annas = AccountId(UUID.randomUUID())
    private val johns = AccountId(UUID.randomUUID())

    /**
     * Anna's request is so slow that the recovery job stores an outcome first. Anna gets that one, and it stays. In the
     * last row the ledger contradicts it, which must never happen: money has moved for a rejected transfer.
     */
    @ParameterizedTest(name = "the job stored {0}, the ledger then {1} the request: {2}")
    @CsvSource(
        "completed, books,           completed",
        "rejected,  refuses,         rejected",
        "completed, refuses,         completed",
        "completed, does not answer, completed",
        "rejected,  does not answer, rejected",
        "rejected,  books,           an error",
    )
    fun givesAnnaTheOutcomeThatTheRecoveryJobStoredFirst(
        stored: String,
        answer: String,
        expected: String,
    ) {
        val ledger = SlowLedger(answerOf(answer), meanwhile = { transfers.update(decided(it, stored)) })
        val send = { service(ledger).send(fifty()) }

        if (expected == "an error") {
            shouldThrowExactly<IllegalStateException>(send)
        } else {
            send() shouldBe SendTransferResult.Sent(decided(ledger.asked.single(), expected))
        }

        val t1 = ledger.asked.single()
        transfers.findById(t1.id) shouldBe decided(t1, stored)
    }

    /**
     * The other way round: the job has asked the ledger again, and Anna's request stores its outcome before the job
     * gets an answer. That outcome stays, and the job goes on, except when the ledger contradicts it.
     */
    @ParameterizedTest(name = "the request stored {0}, the ledger then {1} the job: {2}")
    @CsvSource(
        "completed, books,           kept",
        "rejected,  refuses,         kept",
        "completed, refuses,         kept",
        "completed, does not answer, kept",
        "rejected,  does not answer, kept",
        "rejected,  books,           an error",
    )
    fun keepsTheOutcomeThatAnnasRequestStoredFirst(
        stored: String,
        answer: String,
        expected: String,
    ) {
        val t1 = requestedTransfer()
        val ledger = SlowLedger(answerOf(answer), meanwhile = { transfers.update(decided(it, stored)) })
        val recover = { job(t1, ledger).recoverDue() }

        if (expected == "kept") recover() else shouldThrowExactly<IllegalStateException>(recover)

        ledger.asked shouldBe listOf(t1)
        transfers.findById(t1.id) shouldBe decided(t1, stored)
    }

    /** This rejection has another reason than the ledger's answer that comes second, so a test can tell them apart. */
    private fun decided(
        transfer: Transfer,
        outcome: String,
    ) = if (outcome == "completed") transfer.complete() else transfer.reject(TransferRejection.AccountClosed)

    private fun answerOf(name: String) =
        when (name) {
            "books" -> BookingResult.Booked(Instant.parse("2026-12-31T09:00:00Z"))
            "refuses" -> BookingResult.Refused(TransferRejection.InsufficientFunds)
            else -> BookingResult.Unknown
        }

    private fun requestedTransfer(): Transfer =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = anna,
                from = annas,
                to = johns,
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-31T08:58:00Z"),
            ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
            .also(transfers::add)

    /** Only [due] is due: other tests may have left unfinished transfers in the same database. */
    private fun job(
        due: Transfer,
        ledger: LedgerClient,
    ): RecoverTransfersService {
        val left = mutableListOf(due)
        val unfinished =
            object : UnfinishedTransferRepository {
                override fun takeNextDue(now: Instant) = left.removeFirstOrNull()
            }
        return RecoverTransfersService(unfinished, ledger, outcome, Clock.systemUTC())
    }

    private fun fifty() =
        SendTransferCommand(anna, annas, johns, Money(5000, Currency.EUR), key = UUID.randomUUID().toString())

    private fun service(ledger: LedgerClient) =
        SendTransferService(
            ledger,
            requests,
            intake,
            outcome,
            Fee(50),
            LedgerWait(atMost = Duration.ofMillis(1500), lookEvery = Duration.ofMillis(50)),
            Clock.fixed(Instant.parse("2026-12-31T09:00:00Z"), ZoneOffset.UTC),
        )

    /** Something happens [meanwhile], before the caller gets its [answer]. */
    private inner class SlowLedger(
        private val answer: BookingResult,
        private val meanwhile: (Transfer) -> Unit,
    ) : LedgerClient {
        val asked = mutableListOf<Transfer>()

        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = ask()

        override fun findCustomerAccount(id: AccountId) = CustomerAccount(id, anna, Money(10_000, Currency.EUR))

        override fun findFeeAccounts(currency: Currency) = listOf(AccountId(UUID.randomUUID()))

        override fun book(transfer: Transfer): BookingResult {
            asked += transfer
            meanwhile(transfer)
            return answer
        }

        override fun reverse(transfer: TransferId) = error("No transfer is reversed here")
    }
}
