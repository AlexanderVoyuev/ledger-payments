package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import com.ninjasquad.springmockk.MockkBean
import io.github.alexandervoyuev.ledgerpayments.transfers.TestTokens
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferAsOfficerUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.TransferWithReversals
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.IdempotencyKeyReusedException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.assertj.MockMvcTester
import java.time.Instant
import java.util.UUID

@WebMvcTest(TransferController::class)
@Import(SecurityConfiguration::class, TestTokens::class)
class TransferControllerTest(
    @Autowired private val mvc: MockMvcTester,
) {
    @MockkBean
    private lateinit var sendTransfer: SendTransferUseCase

    @MockkBean
    private lateinit var getTransfer: GetTransferUseCase

    @MockkBean
    private lateinit var getTransferAsOfficer: GetTransferAsOfficerUseCase

    @MockkBean
    private lateinit var reverseTransfer: ReverseTransferUseCase

    private val command =
        SendTransferCommand(
            sender = CustomerId(UUID.fromString(ANNA)),
            from = AccountId(UUID.fromString(ANNAS)),
            to = AccountId(UUID.fromString(JOHNS)),
            amount = Money(5000, Currency.EUR),
            key = "K1",
        )

    /** The outcome is not known yet: accepted, and Anna can look it up (send-transfer.md Rule 6). */
    @Test
    fun answersAcceptedWhileTheTransferIsPending() {
        every { sendTransfer.send(command) } returns SendTransferResult.Sent(requested().awaitLedger())

        val response = send(FIFTY_EUROS)

        assertThat(response).hasStatus(202).hasHeader(HttpHeaders.LOCATION, "/api/v1/transfers/$ID")
        assertThat(response).bodyJson().isStrictlyEqualTo(
            """
            {"id": "$ID", "state": "PENDING", "fromAccountId": "$ANNAS", "toAccountId": "$JOHNS",
             "amountMinor": 5000, "feeMinor": 50, "currency": "EUR", "createdAt": "2026-12-28T09:00:00Z"}
            """,
        )
    }

    /** Nobody could check the accounts, so there is no transfer (send-transfer.md Q13). */
    @Test
    fun asksToTryAgainLaterWhileTheLedgerIsUnavailable() {
        every { sendTransfer.send(command) } throws LedgerUnavailableException(RuntimeException("down"))

        val response = send(FIFTY_EUROS)

        assertThat(response).hasStatus(503).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("TEMPORARILY_UNAVAILABLE")
        assertThat(response).bodyJson().extractingPath("$.instance").isEqualTo("/api/v1/transfers")
        assertThat(response).bodyJson().doesNotHavePath("$.transferId")
    }

    @Test
    fun refusesABodyItCannotRead() {
        val response = send("""{"fromAccountId": "not an id"}""")

        assertThat(response).hasStatus(400)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED")
        verify(exactly = 0) { sendTransfer.send(any()) }
    }

    /** Such a key says nothing about which request it belongs to (send-transfer.md Rule 5). */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["no key", "empty", "spaces", "256 characters"])
    fun refusesAKeyItCannotUse(key: String) {
        val unusable =
            when (key) {
                "no key" -> null
                "empty" -> ""
                "spaces" -> "   "
                "256 characters" -> "k".repeat(256)
                else -> error(key)
            }

        val response = send(FIFTY_EUROS, unusable)

        assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED")
        assertThat(response)
            .bodyJson()
            .extractingPath("$.detail")
            .isEqualTo("The Idempotency-Key header is required: 1 to 255 characters, not only spaces")
        verify(exactly = 0) { sendTransfer.send(any()) }
    }

    /** A repeat is answered as the transfer is now, a rejected one too, and always marked (send-transfer.md Rule 5). */
    @ParameterizedTest(name = "{0}")
    @CsvSource("REQUESTED, 202", "COMPLETED, 201", "PENDING, 202", "REJECTED, 422")
    fun marksARepeat(
        state: String,
        status: Int,
    ) {
        val transfer =
            when (state) {
                "REQUESTED" -> requested()
                "COMPLETED" -> requested().complete()
                "PENDING" -> requested().awaitLedger()
                "REJECTED" -> requested().reject(TransferRejection.InsufficientFunds)
                else -> error(state)
            }
        every { sendTransfer.send(command) } returns SendTransferResult.Replayed(transfer)

        val response = send(FIFTY_EUROS)

        assertThat(response).hasStatus(status).hasHeader("Idempotent-Replayed", "true")
        if (state == "REJECTED") {
            assertThat(response).bodyJson().extractingPath("$.transferId").isEqualTo(ID)
        } else {
            assertThat(response).bodyJson().extractingPath("$.id").isEqualTo(ID)
            assertThat(response).bodyJson().extractingPath("$.state").isEqualTo(state)
        }
    }

    /** This request has no transfer of its own, so none is named (send-transfer.md Rule 5). */
    @Test
    fun refusesAKeyThatWasUsedForAnotherTransfer() {
        every { sendTransfer.send(command) } throws IdempotencyKeyReusedException()

        val response = send(FIFTY_EUROS)

        assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("IDEMPOTENCY_KEY_REUSED")
        assertThat(response).bodyJson().doesNotHavePath("$.transferId")
    }

    /** Every request needs its own permission: sending is not enough to look (sign-in.md Rule 5). */
    @Test
    fun showsATransferToASignInThatMayReadTransfers() {
        val transfer = requested().complete()
        every { getTransfer.get(transfer.id, transfer.sender) } returns transfer

        val refused = lookUp(TestTokens.sendOnlyTokenFor(ANNA))
        assertThat(refused).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(refused).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION")
        verify(exactly = 0) { getTransfer.get(any(), any()) }

        val shown = lookUp(TestTokens.readOnlyTokenFor(ANNA))
        assertThat(shown).hasStatus(200)
        assertThat(shown).bodyJson().isStrictlyEqualTo(
            """
            {"id": "$ID", "state": "COMPLETED", "fromAccountId": "$ANNAS", "toAccountId": "$JOHNS",
             "amountMinor": 5000, "feeMinor": 50, "currency": "EUR", "createdAt": "2026-12-28T09:00:00Z"}
            """,
        )
    }

    /** Spring MVC answers HEAD with the GET handler, so it needs the same permission (sign-in.md Rule 5). */
    @Test
    fun refusesAHeadRequestWithoutThePermissionToRead() {
        // Anna's own transfer, so a HEAD that got past the check would answer 200.
        val transfer = requested().complete()
        every { getTransfer.get(transfer.id, transfer.sender) } returns transfer

        val response =
            mvc
                .head()
                .uri("/api/v1/transfers/$ID")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${TestTokens.sendOnlyTokenFor(ANNA)}")
                .exchange()

        assertThat(response).hasStatus(403)
        verify(exactly = 0) { getTransfer.get(any(), any()) }
    }

    /** Looking worked, so it is not answered with the refusal itself (send-transfer.md Rule 7, Q18). */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["INSUFFICIENT_FUNDS", "ACCOUNT_CLOSED", "CURRENCY_MISMATCH"])
    fun showsWhyATransferWasRejected(reason: String) {
        val rejection =
            when (reason) {
                "INSUFFICIENT_FUNDS" -> TransferRejection.InsufficientFunds
                "ACCOUNT_CLOSED" -> TransferRejection.AccountClosed
                "CURRENCY_MISMATCH" -> TransferRejection.CurrencyMismatch
                else -> error(reason)
            }
        val transfer = requested().reject(rejection)
        every { getTransfer.get(transfer.id, transfer.sender) } returns transfer

        val response = lookUp(TestTokens.tokenFor(ANNA))

        assertThat(response).hasStatus(200)
        assertThat(response).bodyJson().isStrictlyEqualTo(
            """
            {"id": "$ID", "state": "REJECTED", "rejectionReason": "$reason", "fromAccountId": "$ANNAS",
             "toAccountId": "$JOHNS", "amountMinor": 5000, "feeMinor": 50, "currency": "EUR",
             "createdAt": "2026-12-28T09:00:00Z"}
            """,
        )
    }

    /** Neither who reversed it nor why, which only the bank sees (reverse-transfer.md Rule 7, Q8). */
    @Test
    fun showsItsSenderWhenATransferWasReversed() {
        val transfer = requested().complete().reverse(BOOKED_AT)
        every { getTransfer.get(transfer.id, transfer.sender) } returns transfer

        val response = lookUp(TestTokens.tokenFor(ANNA))

        assertThat(response).hasStatus(200)
        assertThat(response).bodyJson().isStrictlyEqualTo(
            """
            {"id": "$ID", "state": "REVERSED", "reversedAt": "2026-12-30T09:00:01Z", "fromAccountId": "$ANNAS",
             "toAccountId": "$JOHNS", "amountMinor": 5000, "feeMinor": 50, "currency": "EUR",
             "createdAt": "2026-12-28T09:00:00Z"}
            """,
        )
    }

    @Test
    fun refusesAnIdThatIsNotAUuid() {
        val response = lookUp(TestTokens.tokenFor(ANNA), id = "abc")

        assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED")
        assertThat(response).bodyJson().extractingPath("$.detail").isEqualTo("Parameter id is not valid")
        verify(exactly = 0) { getTransfer.get(any(), any()) }
    }

    /** 202 while nobody knows whether the money is back: it is still completed (reverse-transfer.md Rule 6). */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource("REVERSED, 201", "COMPLETED, 202")
    fun reversesATransferForABankOfficer(
        state: String,
        status: Int,
    ) {
        val completed = requested().complete()
        val command = ReverseTransferCommand(completed.id, OfficerId(UUID.fromString(OFFICER)), "Sent twice", "R1")
        every { reverseTransfer.reverse(command) } returns
            ReverseTransferResult.Asked(if (state == "REVERSED") completed.reverse(BOOKED_AT) else completed)

        val response = reverse(TestTokens.officerTokenFor(OFFICER))

        assertThat(response).hasStatus(status).hasHeader(HttpHeaders.LOCATION, "/api/v1/transfers/$ID")
        val reversedAt = if (state == "REVERSED") """"reversedAt": "2026-12-30T09:00:01Z",""" else ""
        assertThat(response).bodyJson().isStrictlyEqualTo(
            """
            {"id": "$ID", "state": "$state", $reversedAt "fromAccountId": "$ANNAS", "toAccountId": "$JOHNS",
             "amountMinor": 5000, "feeMinor": 50, "currency": "EUR", "createdAt": "2026-12-28T09:00:00Z"}
            """,
        )
    }

    /** Its state may change, so the officer can ask again once it is completed (reverse-transfer.md Rule 2). */
    @Test
    fun refusesToReverseATransferThatIsNotCompleted() {
        every { reverseTransfer.reverse(any()) } returns ReverseTransferResult.NotReversible

        val response = reverse(TestTokens.officerTokenFor(OFFICER))

        assertThat(response).hasStatus(409).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().isStrictlyEqualTo(
            """
            {"title": "Conflict", "status": 409, "code": "TRANSFER_NOT_REVERSIBLE",
             "detail": "Only a completed transfer can be reversed, and only once",
             "instance": "/api/v1/transfers/$ID/reversal"}
            """,
        )
    }

    /**
     * The officer is told at once, and sees it again when they look the transfer up (reverse-transfer.md Rule 4, Q5).
     * Only when the ledger knows no booking do the two differ: the officer can do nothing about that.
     */
    @ParameterizedTest(name = "{0}: {1} {2}")
    @CsvSource(
        "INSUFFICIENT_FUNDS, 422, INSUFFICIENT_FUNDS,      The receiver does not hold the amount any more",
        "ACCOUNT_CLOSED,     422, ACCOUNT_CLOSED,          One of the two accounts is closed",
        "ENTRY_NOT_FOUND,    409, TRANSFER_NOT_REVERSIBLE, 'Only a completed transfer can be reversed, and only once'",
    )
    fun tellsAnOfficerWhyTheLedgerRefused(
        refusalReason: String,
        status: Int,
        code: String,
        detail: String,
    ) {
        val refusal =
            when (refusalReason) {
                "INSUFFICIENT_FUNDS" -> ReversalRefusal.InsufficientFunds
                "ACCOUNT_CLOSED" -> ReversalRefusal.AccountClosed
                else -> ReversalRefusal.NothingToReverse
            }
        val transfer = requested().complete()
        val refused = reversalAt("2026-12-30T09:00:00Z", "Sent twice").refuse(refusal)
        every { reverseTransfer.reverse(any()) } returns ReverseTransferResult.Refused(refusal)
        every { getTransferAsOfficer.get(transfer.id) } returns TransferWithReversals(transfer, listOf(refused))

        val response = reverse(TestTokens.officerTokenFor(OFFICER))

        assertThat(response).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo(code)
        assertThat(response).bodyJson().extractingPath("$.detail").isEqualTo(detail)
        assertThat(lookUp(TestTokens.officerTokenFor(OFFICER))).bodyJson().extractingPath("$.reversals[0]").isEqualTo(
            mapOf(
                "state" to "REFUSED",
                "refusalReason" to refusalReason,
                "officerId" to OFFICER,
                "requestedAt" to "2026-12-30T09:00:00Z",
                "reason" to "Sent twice",
            ),
        )
    }

    /** Such a sign-in is misconfigured, so it may not act as an officer (reverse-transfer.md Rule 1). */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["transfers:read", "transfers:write", "accounts:read", "accounts:write"])
    fun refusesToReverseForAnOfficerWhoIsAlsoACustomer(customerPermission: String) {
        val response = reverse(TestTokens.officerTokenWith(customerPermission, OFFICER))

        assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION")
        verify(exactly = 0) { reverseTransfer.reverse(any()) }
    }

    /** No sign-in is both, so this one is misconfigured and no officer's (reverse-transfer.md Rule 1). */
    @Test
    fun refusesAnOfficerWhoIsAlsoAService() {
        val both = TestTokens.officerTokenWith("ledger:book", OFFICER)

        listOf(reverse(both), lookUp(both)).forEach {
            assertThat(it).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
            assertThat(it).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION")
        }
        verify(exactly = 0) { reverseTransfer.reverse(any()) }
        verify(exactly = 0) { getTransferAsOfficer.get(any()) }
    }

    /** A refused reversal uses up its key too, so its repeat is marked as well (reverse-transfer.md Rule 5, Q5). */
    @ParameterizedTest(name = "{0}, repeated {1}: {2}")
    @CsvSource(
        "reversed,           true,  201",
        "not known yet,      true,  202",
        "insufficient funds, true,  422",
        "nothing to reverse, true,  409",
        "reversed,           false, 201",
        "insufficient funds, false, 422",
    )
    fun marksTheRepeatOfAReversal(
        outcome: String,
        repeated: Boolean,
        status: Int,
    ) {
        val completed = requested().complete()
        every { reverseTransfer.reverse(any()) } returns
            when (outcome) {
                "reversed" -> ReverseTransferResult.Asked(completed.reverse(BOOKED_AT), repeated)
                "not known yet" -> ReverseTransferResult.Asked(completed, repeated)
                "insufficient funds" -> ReverseTransferResult.Refused(ReversalRefusal.InsufficientFunds, repeated)
                "nothing to reverse" -> ReverseTransferResult.Refused(ReversalRefusal.NothingToReverse, repeated)
                else -> error(outcome)
            }

        val response = reverse(TestTokens.officerTokenFor(OFFICER))

        assertThat(response).hasStatus(status)
        response.response.getHeader("Idempotent-Replayed") shouldBe if (repeated) "true" else null
    }

    /** The key works as for transfers (reverse-transfer.md Rule 5). */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["no key", "empty", "spaces", "256 characters"])
    fun refusesAReversalWithoutAGoodKey(mistake: String) {
        val key =
            when (mistake) {
                "no key" -> null
                "empty" -> ""
                "spaces" -> "   "
                else -> "k".repeat(256)
            }

        val response = reverse(TestTokens.officerTokenFor(OFFICER), key = key)

        assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED")
        assertThat(response)
            .bodyJson()
            .extractingPath("$.detail")
            .isEqualTo("The Idempotency-Key header is required: 1 to 255 characters, not only spaces")
        verify(exactly = 0) { reverseTransfer.reverse(any()) }
    }

    /** The officer is told about the request they sent, which is not a transfer. */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "no body,    The request body is missing or not valid",
        "no reason,  The request body is missing or not valid",
        "a wrong id, Parameter id is not valid",
    )
    fun refusesAReversalItCannotRead(
        mistake: String,
        detail: String,
    ) {
        val response =
            reverse(
                TestTokens.officerTokenFor(OFFICER),
                id = if (mistake == "a wrong id") "abc" else ID,
                body =
                    when (mistake) {
                        "no body" -> ""
                        "no reason" -> "{}"
                        else -> SENT_TWICE
                    },
            )

        assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED")
        assertThat(response).bodyJson().extractingPath("$.detail").isEqualTo(detail)
        verify(exactly = 0) { reverseTransfer.reverse(any()) }
    }

    /** As its sender sees it, and with every reversal that was asked for (reverse-transfer.md Rule 1, Q1). */
    @Test
    fun showsABankOfficerATransferWithItsReversals() {
        val transfer = requested().complete()
        val done = reversalAt("2026-12-30T09:00:00Z", "Sent twice").complete()
        val pending = reversalAt("2026-12-30T10:00:00Z", "Asked again")
        every { getTransferAsOfficer.get(transfer.id) } returns TransferWithReversals(transfer, listOf(done, pending))

        val response = lookUp(TestTokens.officerTokenFor(OFFICER))

        assertThat(response).hasStatus(200)
        assertThat(response).bodyJson().isStrictlyEqualTo(
            """
            {"id": "$ID", "state": "COMPLETED", "fromAccountId": "$ANNAS", "toAccountId": "$JOHNS",
             "amountMinor": 5000, "feeMinor": 50, "currency": "EUR", "createdAt": "2026-12-28T09:00:00Z",
             "reversals": [
               {"state": "DONE", "officerId": "$OFFICER", "requestedAt": "2026-12-30T09:00:00Z",
                "reason": "Sent twice"},
               {"state": "PENDING", "officerId": "$OFFICER", "requestedAt": "2026-12-30T10:00:00Z",
                "reason": "Asked again"}
             ]}
            """,
        )
    }

    /** What it may do as a customer stays, and as a customer it did not send the transfer (sign-in.md Q14). */
    @Test
    fun treatsAnOfficerWhoMayReadTransfersOnlyAsACustomer() {
        val transfer = requested().complete()
        every { getTransfer.get(transfer.id, CustomerId(UUID.fromString(OFFICER))) } returns null
        every { getTransferAsOfficer.get(transfer.id) } returns TransferWithReversals(transfer, emptyList())

        val response = lookUp(TestTokens.officerTokenWith("transfers:read", OFFICER))

        assertThat(response).hasStatus(404).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("TRANSFER_NOT_FOUND")
        verify(exactly = 0) { getTransferAsOfficer.get(any()) }
    }

    private fun reversalAt(
        time: String,
        reason: String,
    ) = Reversal.request(
        ReversalId(UUID.randomUUID()),
        TransferId(UUID.fromString(ID)),
        OfficerId(UUID.fromString(OFFICER)),
        reason,
        Instant.parse(time),
    )

    private fun reverse(
        token: String,
        id: String = ID,
        body: String = SENT_TWICE,
        key: String? = "R1",
    ) = mvc
        .post()
        .uri("/api/v1/transfers/$id/reversal")
        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        .apply { key?.let { header("Idempotency-Key", it) } }
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange()

    private fun lookUp(
        token: String,
        id: String = ID,
    ) = mvc
        .get()
        .uri("/api/v1/transfers/$id")
        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        .exchange()

    private fun requested() =
        Transfer.request(
            TransferId(UUID.fromString(ID)),
            command.sender,
            command.from,
            command.to,
            command.amount,
            Fee(50),
            Instant.parse("2026-12-28T09:00:00Z"),
        )

    /** Sends no `Idempotency-Key` header when [key] is null. */
    private fun send(
        body: String,
        key: String? = "K1",
    ) = mvc
        .post()
        .uri("/api/v1/transfers")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${TestTokens.tokenFor(ANNA)}")
        .apply { key?.let { header("Idempotency-Key", it) } }
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange()

    private companion object {
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T09:00:01Z")
        const val ANNA = "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64"
        const val OFFICER = "c4e7a1d8-5b2f-4e93-a6c0-9d8f7e6b5a41"
        const val SENT_TWICE = """{"reason": "Sent twice"}"""
        const val ANNAS = "0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b"
        const val JOHNS = "7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f"
        const val ID = "f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607"
        const val FIFTY_EUROS =
            """{"fromAccountId": "$ANNAS", "toAccountId": "$JOHNS", "amountMinor": 5000, "currency": "EUR"}"""
    }
}
