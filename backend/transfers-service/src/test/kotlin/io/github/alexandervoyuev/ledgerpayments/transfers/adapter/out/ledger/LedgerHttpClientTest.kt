package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.ledger

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import com.github.tomakehurst.wiremock.http.Fault
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerAccount
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.util.UUID

class LedgerHttpClientTest {
    /** Stands in for the ledger, and for Keycloak, where the service signs in as itself. */
    private val server = WireMockServer(options().bindAddress("127.0.0.1").dynamicPort()).apply { start() }

    private val ledger = ledgerClient()

    @AfterEach
    fun stop() {
        SecurityContextHolder.clearContext()
        server.stop()
    }

    @Test
    fun findsTheOwnerAndTheBalanceOfACustomersAccount() {
        signsIn()
        lookupAnswers(
            okJson(
                """
                {"id": "${ANNAS.value}", "ownerId": "${ANNA.value}", "currency": "USD", "status": "OPEN",
                 "availableBalanceMinor": 30}
                """,
            ),
        )

        ledger.findCustomerAccount(ANNAS) shouldBe CustomerAccount(ANNAS, ANNA, Money(30, Currency.USD))
    }

    @Test
    fun findsNoAccountWhenTheLedgerKnowsNone() {
        signsIn()
        lookupAnswers(problem(404, "ACCOUNT_NOT_FOUND"))

        ledger.findCustomerAccount(ANNAS) shouldBe null
    }

    /** A 404 that is not the ledger's own, such as a wrong address, says nothing about the account. */
    @ParameterizedTest
    @ValueSource(strings = ["plain 404", "500", "401", "too late", "closed connection", "not JSON"])
    fun saysThatTheLedgerIsUnavailableWhenNobodyKnowsAboutTheAccount(answer: String) {
        signsIn()
        lookupAnswers(answerOf(answer))

        shouldThrowExactly<LedgerUnavailableException> { ledger.findCustomerAccount(ANNAS) }
    }

    /** Without its own sign-in, the service cannot ask the ledger (send-transfer.md Q13). */
    @Test
    fun saysThatTheLedgerIsUnavailableWhenTheServiceCannotSignIn() {
        signInAnswers(aResponse().withStatus(503))

        shouldThrowExactly<LedgerUnavailableException> { ledger.findCustomerAccount(ANNAS) }
    }

    /** Keycloak hangs. Anna waits a limited time for it, as she does for the ledger. */
    @Test
    fun doesNotWaitForeverForItsOwnSignIn() {
        signInAnswers(tokenAnswer().withFixedDelay(TOO_LATE))
        lookupAnswers(okJson("""{"ownerId": "${ANNA.value}"}"""))

        shouldThrowExactly<LedgerUnavailableException> { ledger.findCustomerAccount(ANNAS) }
    }

    @Test
    fun findsTheBanksFeeAccountsInACurrency() {
        signsIn()
        feeAccountsAnswer(
            "USD",
            okJson(
                """
                {"items": [{"id": "2e5f8a1b-3c4d-4e6f-9b8a-0d1c2b3a4f5e"},
                           {"id": "9d8c7b6a-5f4e-4d3c-8b2a-1f0e9d8c7b6a"}]}
                """,
            ),
        )

        ledger.findFeeAccounts(Currency.USD) shouldBe
            listOf(FEES, AccountId(UUID.fromString("9d8c7b6a-5f4e-4d3c-8b2a-1f0e9d8c7b6a")))
    }

    /** Without a fee account no booking can be asked for, so there is no transfer (send-transfer.md Q13). */
    @ParameterizedTest
    @ValueSource(strings = ["plain 404", "500", "401", "too late", "closed connection", "not JSON"])
    fun saysThatTheLedgerIsUnavailableWhenItDoesNotNameItsFeeAccounts(answer: String) {
        signsIn()
        feeAccountsAnswer("EUR", answerOf(answer))

        shouldThrowExactly<LedgerUnavailableException> { ledger.findFeeAccounts(Currency.EUR) }
    }

    /** They never change, so one good answer is enough. A failure is not kept, or no transfer could be sent again. */
    @Test
    fun asksForTheFeeAccountsOnlyUntilTheLedgerHasNamedThem() {
        signsIn()
        feeAccountsAnswer("EUR", answerOf("500"))
        shouldThrowExactly<LedgerUnavailableException> { ledger.findFeeAccounts(Currency.EUR) }

        feeAccountsAnswer("EUR", okJson("""{"items": [{"id": "${FEES.value}"}]}"""))
        ledger.findFeeAccounts(Currency.EUR) shouldBe listOf(FEES)

        feeAccountsAnswer("EUR", answerOf("500"))
        ledger.findFeeAccounts(Currency.EUR) shouldBe listOf(FEES)

        server.verify(2, getRequestedFor(urlEqualTo("/internal/accounts?kind=FEE&currency=EUR")))
    }

    /** An empty list names no account to book the fee to (send-transfer.md Q13), so it is not kept either. */
    @Test
    fun saysThatTheLedgerIsUnavailableWhileItHasNoFeeAccounts() {
        signsIn()
        feeAccountsAnswer("EUR", okJson("""{"items": []}"""))
        shouldThrowExactly<LedgerUnavailableException> { ledger.findFeeAccounts(Currency.EUR) }

        feeAccountsAnswer("EUR", okJson("""{"items": [{"id": "${FEES.value}"}]}"""))
        ledger.findFeeAccounts(Currency.EUR) shouldBe listOf(FEES)
    }

    /** The transfer's id is the key, so the ledger books it once however often it is asked. */
    @Test
    fun asksTheLedgerToBookTheTransferUnderItsId() {
        signsIn()
        bookingAnswers(answerOf("booked with time"))

        ledger.book(TRANSFER) shouldBe BookingResult.Booked(BOOKED_AT)

        server.verify(
            1,
            postRequestedFor(urlEqualTo("/internal/bookings"))
                .withHeader("Idempotency-Key", equalTo("f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607"))
                .withRequestBody(
                    equalToJson(
                        """
                        {"kind": "TRANSFER", "postings": [
                          {"accountId": "0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b", "amountMinor": -5050, "currency": "EUR"},
                          {"accountId": "7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f", "amountMinor": 5000, "currency": "EUR"},
                          {"accountId": "2e5f8a1b-3c4d-4e6f-9b8a-0d1c2b3a4f5e", "amountMinor": 50, "currency": "EUR"}]}
                        """,
                    ),
                ),
        )
    }

    /** Anna pays the amount and the fee, each to its own account (send-transfer.md Rule 4). */
    @Test
    fun asksTheLedgerToBookTheFeeAsItsOwnPosting() {
        signsIn()
        bookingAnswers(answerOf("booked with time"))

        ledger.book(TRANSFER.copy(feeAccount = FEES)) shouldBe BookingResult.Booked(BOOKED_AT)

        server.verify(
            1,
            postRequestedFor(urlEqualTo("/internal/bookings")).withRequestBody(
                equalToJson(
                    """
                    {"kind": "TRANSFER", "postings": [
                      {"accountId": "0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b", "amountMinor": -5050, "currency": "EUR"},
                      {"accountId": "7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f", "amountMinor": 5000, "currency": "EUR"},
                      {"accountId": "2e5f8a1b-3c4d-4e6f-9b8a-0d1c2b3a4f5e", "amountMinor": 50, "currency": "EUR"}]}
                    """,
                ),
            ),
        )
    }

    /** The ledger refuses a posting of zero, and the transfer would stay PENDING for good (send-transfer.md Q7). */
    @Test
    fun asksForNoFeePostingWhenThereIsNoFee() {
        signsIn()
        bookingAnswers(answerOf("booked with time"))
        val withoutFee = TRANSFER.copy(amount = Money(30, Currency.EUR), fee = Fee(0), feeAccount = FEES)

        ledger.book(withoutFee) shouldBe BookingResult.Booked(BOOKED_AT)

        server.verify(
            1,
            postRequestedFor(urlEqualTo("/internal/bookings")).withRequestBody(
                equalToJson(
                    """
                    {"kind": "TRANSFER", "postings": [
                      {"accountId": "0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b", "amountMinor": -30, "currency": "EUR"},
                      {"accountId": "7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f", "amountMinor": 30, "currency": "EUR"}]}
                    """,
                ),
            ),
        )
    }

    /** Booked without it, the transfer would be free while the answer shows a fee (send-transfer.md Rule 4). */
    @Test
    fun refusesToBookAFeeThatHasNoAccountToGoTo() {
        signsIn()
        bookingAnswers(answerOf("booked with time"))

        shouldThrowExactly<IllegalStateException> { ledger.book(TRANSFER.copy(feeAccount = null)) }

        server.verify(0, postRequestedFor(urlEqualTo("/internal/bookings")))
    }

    @ParameterizedTest
    @CsvSource("INSUFFICIENT_FUNDS", "ACCOUNT_CLOSED", "CURRENCY_MISMATCH")
    fun saysWhyTheLedgerRefusedToBook(code: String) {
        signsIn()
        bookingAnswers(problem(422, code))

        val reason =
            when (code) {
                "INSUFFICIENT_FUNDS" -> TransferRejection.InsufficientFunds
                "ACCOUNT_CLOSED" -> TransferRejection.AccountClosed
                else -> TransferRejection.CurrencyMismatch
            }
        ledger.book(TRANSFER) shouldBe BookingResult.Refused(reason)
    }

    /**
     * A late answer is not a refusal: the money may have moved (send-transfer.md Rule 6). An answer that Anna can do
     * nothing about, such as a refused sign-in of the service, is not one either.
     */
    @ParameterizedTest
    @ValueSource(
        strings = ["plain 404", "500", "401", "too late", "closed connection", "key reused", "invalid", "not found"],
    )
    fun doesNotKnowTheOutcomeWithoutAnAnswerThatDecidesIt(answer: String) {
        signsIn()
        bookingAnswers(answerOf(answer))

        ledger.book(TRANSFER) shouldBe BookingResult.Unknown
    }

    /**
     * The ledger always says when it booked a transfer. An answer that does not is not one to rely on, so nobody knows
     * the outcome, and the service asks again (publish-transfer-events.md Q5).
     */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource(
        "booked with time,    booked",
        "booked without time, unknown",
        "no body,             unknown",
    )
    fun readsWhenTheLedgerBookedTheTransfer(
        answer: String,
        outcome: String,
    ) {
        signsIn()
        bookingAnswers(answerOf(answer))

        ledger.book(TRANSFER) shouldBe
            if (outcome == "booked") BookingResult.Booked(BOOKED_AT) else BookingResult.Unknown
    }

    /** The accounts were checked, and then the service cannot renew its sign-in (sign-in.md Rule 7). */
    @Test
    fun doesNotKnowTheOutcomeWhenTheServiceCannotSignIn() {
        signInAnswers(aResponse().withStatus(503))

        ledger.book(TRANSFER) shouldBe BookingResult.Unknown
    }

    /**
     * The ledger builds the mirror itself, so it only gets the transfer's id. Without its answer the money may be back
     * with Anna already, so that is not a refusal (reverse-transfer.md Rule 6). The same goes for an answer that does
     * not say when it was booked: the ledger always says it, and Anna is shown that time (Q13).
     */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource(
        "booked with time,    reversed, 1",
        "booked without time, unknown,  1",
        "no body,             unknown,  1",
        "too late,            unknown,  1",
        "closed connection,   unknown,  1",
        "500,                 unknown,  1",
        "401,                 unknown,  1",
        "plain 404,           unknown,  1",
        "no sign-in,          unknown,  0",
    )
    fun asksTheLedgerToReverseATransferByItsId(
        answer: String,
        outcome: String,
        timesAsked: Int,
    ) {
        if (answer == "no sign-in") {
            signInAnswers(aResponse().withStatus(503))
        } else {
            signsIn()
            reversalAnswers(answerOf(answer))
        }

        ledger.reverse(TRANSFER.id) shouldBe
            if (outcome == "reversed") ReversalResult.Reversed(BOOKED_AT) else ReversalResult.Unknown

        server.verify(
            timesAsked,
            postRequestedFor(urlEqualTo("/internal/reversals"))
                .withHeader("Idempotency-Key", equalTo("f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607"))
                .withRequestBody(absent()),
        )
    }

    /** These answers decide the reversal: nothing was given back (reverse-transfer.md Rule 4). */
    @ParameterizedTest
    @ValueSource(strings = ["INSUFFICIENT_FUNDS", "ACCOUNT_CLOSED", "ENTRY_NOT_FOUND"])
    fun saysWhyTheLedgerRefusedToReverse(code: String) {
        signsIn()
        reversalAnswers(problem(422, code))

        val reason =
            when (code) {
                "INSUFFICIENT_FUNDS" -> ReversalRefusal.InsufficientFunds
                "ACCOUNT_CLOSED" -> ReversalRefusal.AccountClosed
                else -> ReversalRefusal.NothingToReverse
            }
        ledger.reverse(TRANSFER.id) shouldBe ReversalResult.Refused(reason)
    }

    /**
     * Only a completed transfer is reversed, so the ledger must know its booking. If it does not, the two services
     * disagree, and the bank's operator must look into it. The other refusals are nothing unusual (reverse-transfer.md
     * Rule 4).
     */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource("ENTRY_NOT_FOUND, 1", "INSUFFICIENT_FUNDS, 0", "ACCOUNT_CLOSED, 0")
    fun alertsTheOperatorOnlyWhenTheLedgerKnowsNoBooking(
        code: String,
        alerts: Int,
    ) {
        signsIn()
        reversalAnswers(problem(422, code))
        val log = LoggerFactory.getLogger(LedgerHttpClient::class.java) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        log.addAppender(lines)

        try {
            ledger.reverse(TRANSFER.id)
        } finally {
            log.detachAppender(lines)
        }

        val alert = "The ledger knows no booking of the completed transfer f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607"
        lines.list.filter { it.level == Level.ERROR }.map { it.formattedMessage } shouldBe List(alerts) { alert }
    }

    /** Each answer alone comes in time, but Anna waits for both of them (send-transfer.md Q16). */
    @Test
    fun givesAllQuestionsOfARequestOneLimitTogether() {
        val patient = ledgerClient(timeout = Duration.ofSeconds(5))
        signsIn()
        lookupAnswers(problem(404, "ACCOUNT_NOT_FOUND").withFixedDelay(600))
        bookingAnswers(answerOf("booked with time").withFixedDelay(600))

        val answers =
            patient.answeringWithin(Duration.ofSeconds(1)) {
                patient.findCustomerAccount(ANNAS) to patient.book(TRANSFER)
            }

        answers shouldBe (null to BookingResult.Unknown)
    }

    /** No booking was asked for, so there is no transfer, and Anna can send it again (send-transfer.md Q16, Q13). */
    @Test
    fun saysThatTheLedgerIsUnavailableWhenTheLimitEndsBeforeTheBooking() {
        val patient = ledgerClient(timeout = Duration.ofSeconds(5))
        signsIn()
        lookupAnswers(problem(404, "ACCOUNT_NOT_FOUND").withFixedDelay(600))
        feeAccountsAnswer("EUR", okJson("""{"items": [{"id": "${FEES.value}"}]}"""))

        patient.answeringWithin(Duration.ofSeconds(1)) {
            patient.findCustomerAccount(ANNAS) shouldBe null
            shouldThrowExactly<LedgerUnavailableException> { patient.findCustomerAccount(ANNAS) }
            // This answer would come at once, but no time is left to ask.
            shouldThrowExactly<LedgerUnavailableException> { patient.findFeeAccounts(Currency.EUR) }
        }

        server.verify(0, getRequestedFor(urlEqualTo("/internal/accounts?kind=FEE&currency=EUR")))
    }

    /** Whoever sends the transfer, and also in the recovery job, where nobody is signed in. */
    @Test
    fun usesOneSignInOfItsOwnForEveryone() {
        signsIn()
        bookingAnswers(answerOf("booked with time"))

        listOf("anna", "john", null).forEach { customer ->
            SecurityContextHolder.getContext().authentication = customer?.let { TestingAuthenticationToken(it, "") }
            ledger.book(TRANSFER) shouldBe BookingResult.Booked(BOOKED_AT)
        }

        server.verify(1, postRequestedFor(urlEqualTo(SIGN_IN)))
    }

    /** For example after Keycloak was set up again: the old token would be refused until it expires. */
    @Test
    fun signsInAgainAfterTheLedgerRefusedItsSignIn() {
        signsIn()
        bookingAnswers(answerOf("401"))
        ledger.book(TRANSFER) shouldBe BookingResult.Unknown
        bookingAnswers(answerOf("booked with time"))

        ledger.book(TRANSFER) shouldBe BookingResult.Booked(BOOKED_AT)

        server.verify(2, postRequestedFor(urlEqualTo(SIGN_IN)))
    }

    private fun ledgerClient(timeout: Duration = SHORT_WAIT): LedgerHttpClient {
        val registrations =
            InMemoryClientRegistrationRepository(
                ClientRegistration
                    .withRegistrationId("ledger-service")
                    .clientId("transfers-service")
                    .clientSecret("transfers-service")
                    .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .tokenUri(server.url(SIGN_IN))
                    .build(),
            )
        val api =
            LedgerClientConfiguration().ledgerApi(
                registrations,
                InMemoryOAuth2AuthorizedClientService(registrations),
                server.baseUrl(),
                timeout,
                timeout,
            )
        return LedgerHttpClient(api, JsonMapper.builder().build())
    }

    private fun signsIn() = signInAnswers(tokenAnswer())

    private fun tokenAnswer() = okJson("""{"access_token": "$TOKEN", "token_type": "Bearer", "expires_in": 300}""")

    private fun signInAnswers(answer: ResponseDefinitionBuilder) {
        server.stubFor(post(SIGN_IN).willReturn(answer))
    }

    private fun lookupAnswers(answer: ResponseDefinitionBuilder) {
        server.stubFor(
            get("/internal/customer-accounts/${ANNAS.value}")
                .withHeader("Authorization", equalTo("Bearer $TOKEN"))
                .willReturn(answer),
        )
    }

    private fun feeAccountsAnswer(
        currency: String,
        answer: ResponseDefinitionBuilder,
    ) {
        server.stubFor(
            get("/internal/accounts?kind=FEE&currency=$currency")
                .withHeader("Authorization", equalTo("Bearer $TOKEN"))
                .willReturn(answer),
        )
    }

    private fun bookingAnswers(answer: ResponseDefinitionBuilder) {
        server.stubFor(
            post("/internal/bookings").withHeader("Authorization", equalTo("Bearer $TOKEN")).willReturn(answer),
        )
    }

    private fun reversalAnswers(answer: ResponseDefinitionBuilder) {
        server.stubFor(
            post("/internal/reversals").withHeader("Authorization", equalTo("Bearer $TOKEN")).willReturn(answer),
        )
    }

    private fun answerOf(name: String): ResponseDefinitionBuilder =
        when (name) {
            "booked without time" -> okJson("{}").withStatus(201)
            "booked with time" -> okJson(BOOKED_ENTRY).withStatus(201)
            "no body" -> aResponse().withStatus(201)
            "plain 404" -> aResponse().withStatus(404)
            "500" -> aResponse().withStatus(500)
            "401" -> problem(401, "UNAUTHENTICATED")
            "too late" -> okJson(BOOKED_ENTRY).withStatus(201).withFixedDelay(TOO_LATE)
            "closed connection" -> aResponse().withFault(Fault.EMPTY_RESPONSE)
            "not JSON" -> aResponse().withHeader("Content-Type", "text/html").withBody("<html>Back soon</html>")
            "key reused" -> problem(422, "IDEMPOTENCY_KEY_REUSED")
            "invalid" -> problem(400, "VALIDATION_FAILED")
            "not found" -> problem(422, "ACCOUNT_NOT_FOUND")
            else -> error(name)
        }

    private fun problem(
        status: Int,
        code: String,
    ) = aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/problem+json")
        .withBody("""{"title": "Refused", "status": $status, "detail": "Refused", "code": "$code"}""")

    private companion object {
        /** As in `docs/api/ledger-service.yaml`. */
        const val BOOKED_ENTRY = """
            {"id": "5b0f7a52-3c1d-4e8f-9a6b-7c8d9e0f1a2b", "bookedAt": "2026-12-30T09:00:00.123456Z", "postings": []}
        """
        const val SIGN_IN = "/realms/ledger-payments/protocol/openid-connect/token"
        const val TOKEN = "transfers-service-token"
        const val TOO_LATE = 900
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T09:00:00.123456Z")
        val SHORT_WAIT: Duration = Duration.ofMillis(300)

        val ANNA = CustomerId(UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64"))
        val ANNAS = AccountId(UUID.fromString("0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b"))
        val JOHNS = AccountId(UUID.fromString("7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f"))
        val FEES = AccountId(UUID.fromString("2e5f8a1b-3c4d-4e6f-9b8a-0d1c2b3a4f5e"))
        val TRANSFER =
            Transfer
                .request(
                    id = TransferId(UUID.fromString("f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607")),
                    sender = ANNA,
                    from = ANNAS,
                    to = JOHNS,
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = Instant.parse("2026-12-28T09:00:00Z"),
                ).charged(Fee(50), listOf(FEES))
    }
}
