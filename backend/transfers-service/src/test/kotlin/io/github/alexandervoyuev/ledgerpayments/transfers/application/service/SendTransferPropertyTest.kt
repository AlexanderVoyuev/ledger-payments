package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferRequestPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.IdempotencyKeyReusedException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.InvalidTransferException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.of
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Rule 5 of send-transfer.md for any sequence of requests: within 24 hours a customer's key creates at most one
 * transfer, which is booked at most once. Every run plays new sequences against the real key store. A failure shows the
 * shortest sequence that Kotest finds, and its seed.
 */
@JooqTest
@Import(
    TestcontainersConfiguration::class,
    TransferRequestPersistenceAdapter::class,
    TransferPersistenceAdapter::class,
    TransferIntake::class,
)
// Every transfer is committed, as in the service, because the database checks a key's transfer only then.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class SendTransferPropertyTest(
    @Autowired private val requests: TransferRequestPersistenceAdapter,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val intake: TransferIntake,
    @Autowired private val jooq: DSLContext,
) {
    @Test
    fun createsAndBooksAtMostOneTransferPerKeyAndCustomerIn24Hours() {
        val outcomes = mutableSetOf<Outcome>()

        runBlocking {
            checkAll(SEQUENCES, Arb.list(anyRequest, 1..LONGEST_SEQUENCE)) { sequence ->
                val customers = TwoCustomers()
                sequence.forEach { outcomes += customers.send(it) }
                customers.storedTransfers() shouldBe customers.created.size
            }
        }

        // Otherwise the sequences would prove nothing about the outcome that is missing.
        outcomes shouldBe Outcome.entries.toSet()
    }

    /** One request, sent [after] the one before it. Few choices, so that keys and bodies often repeat. */
    private data class Request(
        val customer: Int,
        val key: String,
        val amountMinor: Long,
        val after: Duration,
        val ledger: Ledger,
    )

    private enum class Ledger { BOOKS, REFUSES, ANSWERS_TOO_LATE, IS_DOWN, SEES_THE_SERVICE_CRASH }

    private enum class Outcome { SENT, CRASHED, LEDGER_DOWN, REPEATED, KEY_REUSED, INVALID }

    private class Crash : RuntimeException("The service crashed while the ledger was booking")

    /** Two customers who use the same keys, and what Rule 5 says must have become of their requests. */
    private inner class TwoCustomers {
        /** The transfers that must exist, in order, and nothing else may have been booked. */
        val created = mutableListOf<Transfer>()

        private val ids = List(2) { CustomerId(UUID.randomUUID()) }
        private val latest = mutableMapOf<Pair<CustomerId, String>, Transfer>()
        private val ledger = LedgerThatDoesAsTold(ids)
        private var now = Instant.parse("2026-12-29T09:00:00.123456Z")
        private val wait = LedgerWait(atMost = Duration.ofMillis(1500), lookEvery = Duration.ofMillis(50))
        private val clock = ClockShowing { now }
        private val outcome = TransferOutcome(transfers, events = { _, _ -> }, clock)
        private val service = SendTransferService(ledger, requests, intake, outcome, Fee(50), wait, clock)

        fun send(request: Request): Outcome {
            now += request.after
            ledger.next = request.ledger
            ledger.questions = 0
            val sender = ids[request.customer]
            val amount = Money(request.amountMinor, Currency.EUR)
            val command =
                SendTransferCommand(sender, ledger.accounts.getValue(sender), ledger.receiver, amount, request.key)
            val first = latest[sender to request.key]?.takeIf { now < it.createdAt + Duration.ofHours(24) }

            val outcome = if (first == null) sendWithAFreeKey(command) else sendAgain(command, first)

            if (outcome !in setOf(Outcome.SENT, Outcome.CRASHED, Outcome.LEDGER_DOWN)) ledger.questions shouldBe 0
            ledger.booked.map { it.id } shouldBe created.map { it.id }
            return outcome
        }

        private fun sendWithAFreeKey(command: SendTransferCommand): Outcome =
            when {
                command.amount.minor == 0L -> {
                    invalid(command)
                }

                ledger.next == Ledger.IS_DOWN -> {
                    shouldThrowExactly<LedgerUnavailableException> { service.send(command) }
                    Outcome.LEDGER_DOWN
                }

                ledger.next == Ledger.SEES_THE_SERVICE_CRASH -> {
                    shouldThrowExactly<Crash> { service.send(command) }
                    remember(command, ledger.booked.last())
                    Outcome.CRASHED
                }

                else -> {
                    val sent = service.send(command)
                    sent shouldBe SendTransferResult.Sent(sent.transfer)
                    remember(command, sent.transfer)
                    Outcome.SENT
                }
            }

        private fun sendAgain(
            command: SendTransferCommand,
            first: Transfer,
        ): Outcome =
            when (command.amount) {
                first.amount -> {
                    service.send(command) shouldBe SendTransferResult.Replayed(first)
                    Outcome.REPEATED
                }

                Money(0, Currency.EUR) -> {
                    invalid(command)
                }

                else -> {
                    shouldThrowExactly<IdempotencyKeyReusedException> { service.send(command) }
                    Outcome.KEY_REUSED
                }
            }

        private fun invalid(command: SendTransferCommand): Outcome {
            shouldThrowExactly<InvalidTransferException> { service.send(command) }
            return Outcome.INVALID
        }

        private fun remember(
            command: SendTransferCommand,
            transfer: Transfer,
        ) {
            created += transfer
            latest[command.sender to command.key] = transfer
        }

        fun storedTransfers() = jooq.fetchCount(TRANSFER, TRANSFER.SENDER_ID.`in`(ids.map { it.value }))
    }

    private class LedgerThatDoesAsTold(
        customers: List<CustomerId>,
    ) : LedgerClient {
        val accounts = customers.associateWith { AccountId(UUID.randomUUID()) }
        val receiver = AccountId(UUID.randomUUID())
        val feeAccount = AccountId(UUID.randomUUID())
        val booked = mutableListOf<Transfer>()
        var next = Ledger.BOOKS
        var questions = 0

        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = ask()

        override fun findCustomerAccount(id: AccountId): CustomerAccount {
            questions++
            if (next == Ledger.IS_DOWN) throw LedgerUnavailableException(RuntimeException("down"))
            val owner = accounts.entries.firstOrNull { it.value == id }?.key ?: CustomerId(UUID.randomUUID())
            return CustomerAccount(id, owner, Money(10_000, Currency.EUR))
        }

        override fun findFeeAccounts(currency: Currency) = listOf(feeAccount).also { questions++ }

        override fun book(transfer: Transfer): BookingResult {
            questions++
            booked += transfer
            return when (next) {
                Ledger.BOOKS -> BookingResult.Booked(Instant.parse("2026-12-31T09:00:00Z"))
                Ledger.REFUSES -> BookingResult.Refused(TransferRejection.InsufficientFunds)
                Ledger.ANSWERS_TOO_LATE -> BookingResult.Unknown
                Ledger.SEES_THE_SERVICE_CRASH -> throw Crash()
                Ledger.IS_DOWN -> error("Asked to book, although no account could be checked")
            }
        }

        override fun reverse(transfer: TransferId) = error("No transfer is reversed here")
    }

    private companion object {
        const val SEQUENCES = 200
        const val LONGEST_SEQUENCE = 30

        /**
         * A pause is at least 2 seconds, so a retry after a crash never waits (ADR 7). Half of them are at the limit of
         * 24 hours, where mistakes hide: just before it, and exactly at it.
         */
        val anyRequest =
            Arb.bind(
                Arb.of(0, 1),
                Arb.of("K1", "K2"),
                Arb.of(5000L, 5000L, 5000L, 2000L, 0L),
                Arb.of(
                    Duration.ofSeconds(2),
                    Duration.ofHours(7),
                    Duration.ofHours(24).minusNanos(1000),
                    Duration.ofHours(24),
                ),
                Arb.enum<Ledger>(),
                ::Request,
            )
    }
}
