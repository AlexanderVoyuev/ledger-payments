package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountNotFoundException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.InvalidTransferException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRequest
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class SendTransferServiceTest {
    private val books = BookingResult.Booked(Instant.parse("2026-12-31T09:00:00Z"))
    private val anna = CustomerId(UUID.randomUUID())
    private val annas = AccountId(UUID.randomUUID())
    private val johns = AccountId(UUID.randomUUID())
    private val marys = AccountId(UUID.randomUUID())
    private val annasLastThirtyCents = AccountId(UUID.randomUUID())
    private val feeAccounts = List(2) { AccountId(UUID.randomUUID()) }

    /** What happened, in order. */
    private val events = mutableListOf<String>()

    private val stored = mutableListOf<Transfer>()
    private val booked = mutableListOf<Transfer>()

    /** The transfers that a customer's key created and still leads to. */
    private val remembered = mutableMapOf<Pair<CustomerId, String>, Transfer>()

    private val transfers = RecordingTransfers()
    private val requests = RememberedRequests()
    private val claims = mutableListOf<TransferRequest>()
    private val intake = TransferIntake(requests, transfers)

    /** A crash after the booking must leave a trace, so the recovery job can finish the transfer (ADR 7). */
    @Test
    fun savesTheTransferBeforeItAsksTheLedgerToBook() {
        val transfer = service(books).send(fifty(from = annas)).transfer

        transfer.state shouldBe TransferState.Completed
        transfer.sender shouldBe anna
        events shouldBe listOf("add Requested", "book", "update Completed")
    }

    /**
     * The ledger takes a retry for the same booking only if it names the same fee and fee account. So both are decided
     * before the transfer is stored, and the account follows from the transfer's id (send-transfer.md Rule 4).
     */
    @Test
    fun decidesTheFeeAndItsAccountBeforeItStoresTheTransfer() {
        val service = service(books)

        repeat(64) { service.send(fifty(from = annas)) }
        service.send(SendTransferCommand(anna, annasLastThirtyCents, johns, Money(30, Currency.EUR), "K1"))

        booked.map { it.fee } shouldBe List(64) { Fee(50) } + Fee(0)
        booked.map { it.feeAccount }.toSet() shouldBe feeAccounts.toSet()
        booked.forEach { it.charged(it.fee, feeAccounts) shouldBe it }
        stored shouldBe booked
    }

    @Test
    fun keepsATransferThatTheLedgerRefused() {
        val refused = BookingResult.Refused(TransferRejection.AccountClosed)

        service(refused).send(fifty(from = annas)).transfer.state shouldBe
            TransferState.Rejected(TransferRejection.AccountClosed)

        events shouldBe listOf("add Requested", "book", "update Rejected(reason=AccountClosed)")
    }

    @Test
    fun leavesATransferPendingWhenNobodyKnowsWhetherItWasBooked() {
        service(BookingResult.Unknown).send(fifty(from = annas)).transfer.state shouldBe TransferState.Pending

        events shouldBe listOf("add Requested", "book", "update Pending")
    }

    @Test
    fun storesNothingWhenTheAccountIsNotTheSenders() {
        val notAnnas = listOf(AccountId(UUID.randomUUID()), marys)

        notAnnas.forEach { account ->
            shouldThrowExactly<AccountNotFoundException> { service(books).send(fifty(from = account)) }
        }

        events shouldBe emptyList()
    }

    /** The ledger itself would book to a fee account of the bank (send-transfer.md Rule 2). */
    @Test
    fun storesNothingWhenTheReceiverIsNotACustomersAccount() {
        val unknown = AccountId(UUID.randomUUID())

        shouldThrowExactly<AccountNotFoundException> {
            service(books).send(fifty(from = annas).copy(to = unknown))
        }.message shouldBe "Account ${unknown.value} was not found"

        events shouldBe emptyList()
    }

    /** No booking can be asked for, so there is no transfer and sending it again is safe (send-transfer.md Q13). */
    @Test
    fun storesNothingWhenTheLedgerCannotNameItsFeeAccounts() {
        val withoutFeeAccounts =
            object : LedgerClient by LedgerWithTwoAccounts(books) {
                override fun findFeeAccounts(currency: Currency) =
                    throw LedgerUnavailableException(RuntimeException("down"))
            }
        val service = service(withoutFeeAccounts)

        shouldThrowExactly<LedgerUnavailableException> { service.send(fifty(from = annas)) }

        events shouldBe emptyList()
    }

    /** Anna waits for all the answers together, not only for the booking (send-transfer.md Q16). */
    @Test
    fun asksTheLedgerEverythingWithinOneLimit() {
        val limits = mutableListOf<Duration>()
        val questions = mutableListOf<String>()
        val ledger = LedgerWithTwoAccounts(books)
        var withinLimit = false
        val watched =
            object : LedgerClient {
                override fun <T> answeringWithin(
                    limit: Duration,
                    ask: () -> T,
                ): T {
                    limits += limit
                    withinLimit = true
                    return ask().also { withinLimit = false }
                }

                override fun findCustomerAccount(id: AccountId) = asked("account") { ledger.findCustomerAccount(id) }

                override fun findFeeAccounts(currency: Currency) = asked("fees") { ledger.findFeeAccounts(currency) }

                override fun book(transfer: Transfer) = asked("book") { ledger.book(transfer) }

                override fun reverse(transfer: TransferId) = error("No transfer is reversed here")

                private fun <T> asked(
                    question: String,
                    ask: () -> T,
                ): T {
                    questions += if (withinLimit) question else "$question without a limit"
                    return ask()
                }
            }

        service(watched).send(fifty(from = annas))

        limits shouldBe listOf(Duration.ofMillis(1500))
        questions shouldBe listOf("account", "account", "fees", "book")
    }

    /** A repeat is answered while the ledger is down, and books nothing (send-transfer.md Rule 5, Q13). */
    @Test
    fun answersARepeatWithoutAskingTheLedger() {
        val command = fifty(from = annas)
        val sent = service(books).send(command).transfer
        remembered[anna to command.key] = sent
        events.clear()
        val whileTheLedgerIsDown = service(LedgerNobodyMayAsk)

        whileTheLedgerIsDown.send(command).transfer shouldBe sent

        events shouldBe emptyList()
    }

    /** Both found the key unused, and only one can claim it (send-transfer.md Rule 5). */
    @Test
    fun createsOneTransferWhenARequestAndItsRetryBothFindTheKeyUnused() {
        val command = fifty(from = annas)
        val first = service(books).send(command).transfer
        claims shouldBe listOf(TransferRequest(anna, command.key, first.id, first.createdAt))
        events.clear()

        serviceWhile(first, claims = command.key).send(command).transfer shouldBe first

        events shouldBe emptyList()
    }

    /** So Anna's app can tell that no new money was sent (send-transfer.md Rule 5). */
    @Test
    fun tellsARepeatFromANewTransfer() {
        val command = fifty(from = annas)

        val first = service(books).send(command)
        val sameMoment = serviceWhile(first.transfer, claims = command.key).send(command)
        val later = service(books).send(command)

        first shouldBe SendTransferResult.Sent(booked.single().complete())
        sameMoment shouldBe SendTransferResult.Replayed(first.transfer)
        later shouldBe SendTransferResult.Replayed(first.transfer)
    }

    /** The first request is still being booked, and both must get the same answer (send-transfer.md Rule 5). */
    @Test
    fun answersARetryAtTheSameMomentOnceTheFirstRequestIsFinished() {
        val command = fifty(from = annas)
        val finished = service(books).send(command).transfer
        val lookUps = mutableListOf(booked.single(), finished)
        val stillBooking =
            object : TransferRequestRepository by requests {
                override fun findTransfer(
                    customer: CustomerId,
                    key: String,
                    now: Instant,
                ) = lookUps.removeFirst()
            }
        val sameMoment = Clock.fixed(finished.createdAt, ZoneOffset.UTC)
        val retry = service(LedgerNobodyMayAsk, stillBooking, sameMoment)

        retry.send(command) shouldBe SendTransferResult.Replayed(finished)

        lookUps shouldBe emptyList()
    }

    /** The first request crashed. Its retry waits 1.5 seconds at most; the recovery job finishes the transfer. */
    @Test
    fun answersARetryWithTheUnfinishedTransferWhenTheFirstRequestNeverFinishes() {
        val command = fifty(from = annas)
        val createdAt = service(books).send(command).transfer.createdAt
        val unfinished = booked.single()
        var lookUps = 0
        val neverFinished =
            object : TransferRequestRepository by requests {
                override fun findTransfer(
                    customer: CustomerId,
                    key: String,
                    now: Instant,
                ): Transfer {
                    check(++lookUps <= 10) { "The retry waits for ever" }
                    return unfinished
                }
            }
        val halfASecondPerLookUp = ClockShowing { createdAt.plusMillis(500L * lookUps) }
        val retry = service(LedgerNobodyMayAsk, neverFinished, halfASecondPerLookUp)

        retry.send(command) shouldBe SendTransferResult.Replayed(unfinished)

        lookUps shouldBe 3
    }

    /** The request itself is invalid, so the answer is the same while the ledger is down. */
    @Test
    fun refusesTheSameAccountOnBothSidesWithoutAskingTheLedger() {
        val service = service(LedgerNobodyMayAsk)

        shouldThrowExactly<InvalidTransferException> { service.send(fifty(from = annas).copy(to = annas)) }
            .message shouldBe "The sender's and the receiver's account are the same"

        events shouldBe emptyList()
    }

    /** PostgreSQL keeps microseconds, and Anna must see the same time now and when she looks it up later. */
    @Test
    fun keepsTheTimeAsPreciselyAsTheDatabaseDoes() {
        service(books).send(fifty(from = annas)).transfer.createdAt shouldBe
            Instant.parse("2026-12-28T09:00:00.123456Z")
    }

    private fun fifty(from: AccountId) =
        SendTransferCommand(anna, from, johns, Money(5000, Currency.EUR), key = UUID.randomUUID().toString())

    private fun service(answer: BookingResult) =
        service(
            LedgerWithTwoAccounts(answer),
            clock = Clock.fixed(Instant.parse("2026-12-28T09:00:00.123456789Z"), ZoneOffset.UTC),
        )

    private fun service(
        ledger: LedgerClient,
        requests: TransferRequestRepository = this.requests,
        clock: Clock = Clock.systemUTC(),
    ) = SendTransferService(
        ledger,
        requests,
        intake,
        TransferOutcome(transfers, events = { _, _ -> }, clock),
        Fee(50),
        LedgerWait(atMost = Duration.ofMillis(1500), lookEvery = Duration.ofMillis(50)),
        clock,
    )

    /** Another request [claims] the key for its transfer while this one is still asking the ledger. */
    private fun serviceWhile(
        other: Transfer,
        claims: String,
    ): SendTransferService {
        val claimedMeanwhile =
            object : LedgerClient by LedgerWithTwoAccounts(books) {
                override fun findFeeAccounts(currency: Currency): List<AccountId> {
                    remembered[anna to claims] = other
                    return feeAccounts
                }
            }
        return service(claimedMeanwhile)
    }

    private inner class LedgerWithTwoAccounts(
        private val answer: BookingResult,
    ) : LedgerClient {
        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = ask()

        override fun findCustomerAccount(id: AccountId) =
            when (id) {
                annas -> CustomerAccount(id, anna, Money(10_000, Currency.EUR))
                annasLastThirtyCents -> CustomerAccount(id, anna, Money(30, Currency.EUR))
                johns, marys -> CustomerAccount(id, CustomerId(UUID.randomUUID()), Money(0, Currency.EUR))
                else -> null
            }

        override fun findFeeAccounts(currency: Currency) = feeAccounts

        override fun book(transfer: Transfer): BookingResult {
            events += "book"
            booked += transfer
            return answer
        }

        override fun reverse(transfer: TransferId) = error("No transfer is reversed here")
    }

    private object LedgerNobodyMayAsk : LedgerClient {
        override fun <T> answeringWithin(
            limit: Duration,
            ask: () -> T,
        ): T = ask()

        override fun findCustomerAccount(id: AccountId) = error("The ledger was asked for an account")

        override fun findFeeAccounts(currency: Currency) = error("The ledger was asked for its fee accounts")

        override fun book(transfer: Transfer) = error("The ledger was asked to book")

        override fun reverse(transfer: TransferId) = error("The ledger was asked to reverse")
    }

    private inner class RememberedRequests : TransferRequestRepository {
        override fun claim(request: TransferRequest): Boolean {
            val free = request.customer to request.key !in remembered
            if (free) claims += request
            return free
        }

        override fun findTransfer(
            customer: CustomerId,
            key: String,
            now: Instant,
        ) = remembered[customer to key]
    }

    private inner class RecordingTransfers : TransferRepository {
        override fun add(transfer: Transfer) {
            events += "add ${transfer.state}"
            stored += transfer
        }

        override fun update(transfer: Transfer) {
            events += "update ${transfer.state}"
        }

        override fun findById(id: TransferId) = error("Nobody looks a transfer up here")

        override fun findForUpdate(id: TransferId) = stored.single { it.id == id }
    }
}
