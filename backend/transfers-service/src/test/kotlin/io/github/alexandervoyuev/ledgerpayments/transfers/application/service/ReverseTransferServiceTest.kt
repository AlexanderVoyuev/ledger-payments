package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.IdempotencyKeyReusedException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRequest
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ReverseTransferServiceTest {
    private val officer = OfficerId(UUID.randomUUID())
    private val requested =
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
    private val t1 = requested.complete()

    /** What happened, in this order. */
    private val events = mutableListOf<String>()
    private val asked = mutableListOf<Reversal>()

    /**
     * The request is stored before the ledger is asked, so a crash does not lose it. Without an answer nobody knows
     * whether the money is back, so nothing more is stored (reverse-transfer.md Rules 3 and 6).
     */
    @ParameterizedTest(name = "the ledger {0}: T1 is {1}")
    @CsvSource(
        "confirms,        Reversed(at=2026-12-30T09:00:01Z), 'reversal Pending, ask within PT1.5S, " +
            "reversal Done, transfer Reversed(at=2026-12-30T09:00:01Z)'",
        "does not answer, Completed, 'reversal Pending, ask within PT1.5S'",
    )
    fun reversesTheTransferOnlyWhenTheLedgerConfirmsIt(
        ledger: String,
        state: String,
        expectedEvents: String,
    ) {
        val answer = if (ledger == "confirms") ReversalResult.Reversed(BOOKED_AT) else ReversalResult.Unknown

        val command = ReverseTransferCommand(t1.id, officer, "Sent twice by mistake", "R1")

        val result = service(t1, answer).reverse(command)

        val transfer = result.shouldBeInstanceOf<ReverseTransferResult.Asked>().transfer
        transfer.state.toString() shouldBe state
        transfer.copy(state = t1.state) shouldBe t1
        events shouldBe expectedEvents.split(", ")
        val request = asked.single()
        request shouldBe Reversal.request(request.id, t1.id, officer, "Sent twice by mistake", NINE)
    }

    /** The refusal is kept, and T1 is not touched, so it stays completed (reverse-transfer.md Rule 4, Q5). */
    @Test
    fun keepsWhyTheLedgerRefused() {
        val service = service(t1, ReversalResult.Refused(INSUFFICIENT_FUNDS))

        val result = service.reverse(ReverseTransferCommand(t1.id, officer, "Sent twice", "R1"))

        result shouldBe ReverseTransferResult.Refused(INSUFFICIENT_FUNDS)
        events shouldBe
            listOf("reversal Pending", "ask within PT1.5S", "reversal Refused(reason=InsufficientFunds)")
    }

    /**
     * An hour ago, the officer's first request with R1 asked to reverse T1 because it was "Sent twice", and this became
     * of it. A repeat gets that outcome again, and the same key for anything else is refused. Neither stores anything
     * or asks the ledger (reverse-transfer.md Rule 5, Q5).
     */
    @ParameterizedTest(name = "T1 {0}, then R1 for {1} and {2}: {3}")
    @CsvSource(
        "reversed, T1,               Sent twice,    reversed",
        "pending,  T1,               Sent twice,    not known yet",
        "refused,  T1,               Sent twice,    refused",
        "reversed, another transfer, Sent twice,    key already used",
        "reversed, T1,               Another cause, key already used",
        "refused,  T1,               Another cause, key already used",
    )
    fun answersARepeatWithTheOutcomeOfItsFirstRequest(
        became: String,
        transfer: String,
        reason: String,
        outcome: String,
    ) {
        val anHourAgo = NINE - Duration.ofHours(1)
        val pending = Reversal.request(ReversalId(UUID.randomUUID()), t1.id, officer, "Sent twice", anHourAgo)
        val first =
            when (became) {
                "reversed" -> pending.complete()
                "refused" -> pending.refuse(INSUFFICIENT_FUNDS)
                else -> pending
            }
        val now = if (became == "reversed") t1.reverse(BOOKED_AT) else t1
        val service = service(now, ReversalResult.Reversed(BOOKED_AT), requests = RememberedRequests(first))
        val asked = if (transfer == "T1") t1.id else TransferId(UUID.randomUUID())
        val ask = { service.reverse(ReverseTransferCommand(asked, officer, reason, "R1")) }

        when (outcome) {
            "reversed" -> ask() shouldBe ReverseTransferResult.Asked(t1.reverse(BOOKED_AT), repeated = true)
            "not known yet" -> ask() shouldBe ReverseTransferResult.Asked(t1, repeated = true)
            "refused" -> ask() shouldBe ReverseTransferResult.Refused(INSUFFICIENT_FUNDS, repeated = true)
            "key already used" -> shouldThrowExactly<IdempotencyKeyReusedException> { ask() }
            else -> error(outcome)
        }
        events shouldBe emptyList()
    }

    /**
     * The officer's first request with R1 arrived just now and is still being answered. Its retry sees what the first
     * column says, one look after the other, and half a second passes with every look. In the last row the first
     * request starts and finishes right after the first look, so T1 is reversed already (reverse-transfer.md Q11).
     */
    @ParameterizedTest(name = "{0}: {1} after {2} looks")
    @CsvSource(
        "'pending, reversed',         reversed,      2",
        "'pending, refused',          refused,       2",
        "'pending, pending, pending', not known yet, 3",
        "'nothing, reversed',         reversed,      2",
    )
    fun waitsForAFirstRequestThatIsStillBeingAnswered(
        seen: String,
        outcome: String,
        looks: Int,
    ) {
        val pending = Reversal.request(ReversalId(UUID.randomUUID()), t1.id, officer, "Sent twice", NINE)
        val requests = RequestsSeen(pending, seen.split(", "))
        val now = if (outcome == "reversed") t1.reverse(BOOKED_AT) else t1
        val halfASecondPerLook = ClockShowing { NINE.plusMillis(500L * requests.looks) }
        val service = service(now, ReversalResult.Reversed(BOOKED_AT), requests = requests, clock = halfASecondPerLook)

        val result = service.reverse(ReverseTransferCommand(t1.id, officer, "Sent twice", "R1"))

        result shouldBe
            when (outcome) {
                "reversed" -> ReverseTransferResult.Asked(t1.reverse(BOOKED_AT), repeated = true)
                "refused" -> ReverseTransferResult.Refused(INSUFFICIENT_FUNDS, repeated = true)
                else -> ReverseTransferResult.Asked(t1, repeated = true)
            }
        requests.looks shouldBe looks
        events shouldBe emptyList()
    }

    /** Nothing is stored either, so such a request leaves no trace (reverse-transfer.md Rule 2, Q5). */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["requested", "pending", "rejected", "reversed", "missing"])
    fun asksTheLedgerOnlyAboutACompletedTransfer(state: String) {
        val stored =
            when (state) {
                "requested" -> requested
                "pending" -> requested.awaitLedger()
                "rejected" -> requested.reject(TransferRejection.InsufficientFunds)
                "reversed" -> t1.reverse(BOOKED_AT)
                "missing" -> null
                else -> error(state)
            }

        val service = service(stored, ReversalResult.Reversed(BOOKED_AT))

        val result = service.reverse(ReverseTransferCommand(t1.id, officer, "Sent twice", "R1"))

        result shouldBe
            if (stored == null) ReverseTransferResult.NotFound else ReverseTransferResult.NotReversible
        events shouldBe emptyList()
    }

    /**
     * Another officer asked at the same moment, so T1 still looks completed, but only one reversal can be stored
     * (reverse-transfer.md Rules 5 and 6).
     */
    @Test
    fun refusesWhileAnotherReversalIsUnderWay() {
        val service = service(t1, ReversalResult.Reversed(BOOKED_AT), RecordingReversals(anotherIsUnderWay = true))

        val result = service.reverse(ReverseTransferCommand(t1.id, officer, "Sent twice", "R1"))

        result shouldBe ReverseTransferResult.NotReversible
        events shouldBe emptyList()
    }

    private fun service(
        stored: Transfer?,
        answer: ReversalResult,
        reversals: ReversalRepository = RecordingReversals(),
        requests: ReversalRequestRepository = RememberedRequests(null),
        clock: Clock = Clock.fixed(NINE, ZoneOffset.UTC),
    ): ReverseTransferService {
        val transfers = StoredTransfers(stored)
        return ReverseTransferService(
            transfers,
            requests,
            ReversalIntake(requests, reversals),
            LedgerThatReverses(answer),
            ReversalOutcome(reversals, transfers, events = { _, _ -> }),
            LedgerWait(atMost = Duration.ofMillis(1500), lookEvery = Duration.ofMillis(50)),
            clock,
        )
    }

    private inner class LedgerThatReverses(
        private val answer: ReversalResult,
    ) : LedgerClient {
        private var limit: Duration? = null

        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T {
            this.limit = limit
            return ask().also { this.limit = null }
        }

        override fun reverse(transfer: TransferId): ReversalResult {
            transfer shouldBe t1.id
            events += "ask within $limit"
            return answer
        }

        override fun findCustomerAccount(id: AccountId) = error("The accounts were checked before")

        override fun findFeeAccounts(currency: Currency) = error("The fee account was chosen before")

        override fun book(transfer: Transfer) = error("The transfer was booked before")
    }

    private inner class StoredTransfers(
        private var stored: Transfer?,
    ) : TransferRepository {
        override fun add(transfer: Transfer) = error("A reversal creates no transfer")

        override fun update(transfer: Transfer) {
            events += "transfer ${transfer.state}"
            stored = transfer
        }

        override fun findById(id: TransferId) = stored?.takeIf { it.id == id }

        override fun findForUpdate(id: TransferId) = error("The transfer was decided before")
    }

    private inner class RecordingReversals(
        private val anotherIsUnderWay: Boolean = false,
    ) : ReversalRepository {
        override fun add(reversal: Reversal): Boolean {
            if (anotherIsUnderWay) return false
            events += "reversal ${reversal.state}"
            asked += reversal
            return true
        }

        override fun update(reversal: Reversal) {
            events += "reversal ${reversal.state}"
        }

        override fun findForUpdate(id: ReversalId) = asked.single { it.id == id }

        override fun findByTransfer(transfer: TransferId) = error("Nobody looks a reversal up here")
    }

    /** Only R1 is remembered, if it was used before. */
    private inner class RememberedRequests(
        private val first: Reversal?,
    ) : ReversalRequestRepository {
        override fun claim(request: ReversalRequest) = first == null || request.key != "R1"

        override fun release(request: ReversalRequest) = Unit

        override fun findReversal(
            officer: OfficerId,
            key: String,
            now: Instant,
        ) = first?.takeIf { it.officer == officer && key == "R1" }
    }

    /** What each look for R1 finds of the [first] request, in this order. */
    private class RequestsSeen(
        private val first: Reversal,
        private val seen: List<String>,
    ) : ReversalRequestRepository {
        var looks = 0
            private set

        override fun claim(request: ReversalRequest) = error("The key belongs to the first request")

        override fun release(request: ReversalRequest) = error("The key belongs to the first request")

        override fun findReversal(
            officer: OfficerId,
            key: String,
            now: Instant,
        ): Reversal? =
            when (seen[looks++]) {
                "nothing" -> null
                "reversed" -> first.complete()
                "refused" -> first.refuse(INSUFFICIENT_FUNDS)
                else -> first
            }
    }

    private companion object {
        val NINE: Instant = Instant.parse("2026-12-30T09:00:00Z")
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T09:00:01Z")
        val INSUFFICIENT_FUNDS = ReversalRefusal.InsufficientFunds
    }
}
