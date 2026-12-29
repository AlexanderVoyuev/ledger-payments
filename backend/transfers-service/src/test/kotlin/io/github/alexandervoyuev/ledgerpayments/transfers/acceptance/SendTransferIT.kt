package io.github.alexandervoyuev.ledgerpayments.transfers.acceptance

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.MappingBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.any
import com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.anyUrl
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlMatching
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2
import com.github.tomakehurst.wiremock.http.Fault
import com.github.tomakehurst.wiremock.http.ResponseDefinition
import com.github.tomakehurst.wiremock.stubbing.ServeEvent
import com.github.tomakehurst.wiremock.stubbing.StubMapping
import io.github.alexandervoyuev.ledgerpayments.transfers.TestClock
import io.github.alexandervoyuev.ledgerpayments.transfers.TestTokens
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.assertj.MockMvcTester
import org.springframework.test.web.servlet.assertj.MvcTestResult
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Acceptance tests for `docs/specs/send-transfer.md`. WireMock stands in for `ledger-service` and Keycloak. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, TestTokens::class, TestClock::class)
class SendTransferIT(
    @Autowired private val mvc: MockMvcTester,
    @Autowired private val json: JsonMapper,
    @Autowired private val clock: TestClock.MovableClock,
) {
    @BeforeEach
    fun forgetEarlierTests() {
        ledger.resetAll()
        balances.forget()
        ledger.stubFor(
            post(SERVICE_SIGN_IN).willReturn(
                okJson("""{"access_token": "$SERVICE_TOKEN", "token_type": "Bearer", "expires_in": 300}"""),
            ),
        )
        FEE_ACCOUNTS.forEach(::ledgerHasFeeAccounts)
    }

    @Nested
    @DisplayName("Rule 1: Must send only from the sender's own open account")
    inner class Rule1 {
        // The postings the ledger is asked to book, with the fee, are tested in Rule 4.
        @ParameterizedTest(name = "{0} sends from {1}: {2}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "Anna           | her own open EUR account       | sent                | 201 | -",
                "Anna           | John's account                 | no transfer         | 422 | ACCOUNT_NOT_FOUND",
                // the same answer as above
                "Anna           | an account that does not exist | no transfer         | 422 | ACCOUNT_NOT_FOUND",
                "Anna           | her own closed account         | REJECTED            | 422 | ACCOUNT_CLOSED",
                "not signed in  | her own open EUR account       | refused at the door | 401 | UNAUTHENTICATED",
                "invalid token  | her own open EUR account       | refused at the door | 401 | UNAUTHENTICATED",
                "read-only Anna | her own open EUR account       | refused at the door | 403 | MISSING_PERMISSION",
            ],
        )
        fun sendsOnlyFromTheSendersOwnOpenAccount(
            whoAsks: String,
            from: String,
            outcome: String,
            status: Int,
            code: String?,
        ) {
            val anna = UUID.randomUUID().toString()
            val fromAccount = accountInTheLedger(from, anna)
            val johnsAccount = ledgerHasAccount(owner = UUID.randomUUID().toString())

            val response = send(tokenOf(whoAsks, anna), fromAccount, johnsAccount, 5000)

            response.response.status shouldBe status
            val answer = body(response)
            answer.path("code").asString(null) shouldBe code
            when (outcome) {
                "sent" -> assertSent(response, fromAccount, johnsAccount)
                "no transfer" -> assertAccountNotFound(answer, fromAccount)
                "REJECTED" -> assertKeptAsRejected(answer)
                "refused at the door" -> assertRefusedAtTheDoor(answer)
                else -> error(outcome)
            }
        }

        private fun tokenOf(
            whoAsks: String,
            anna: String,
        ): String? =
            when (whoAsks) {
                "Anna" -> TestTokens.tokenFor(anna)
                "not signed in" -> null
                "invalid token" -> TestTokens.tokenSignedByAnotherKeyFor(anna)
                "read-only Anna" -> TestTokens.readOnlyTokenFor(anna)
                else -> error(whoAsks)
            }

        /** The ledger books for every account but a closed one, as `close-account.md` Rule 3 says. */
        private fun accountInTheLedger(
            from: String,
            anna: String,
        ): String {
            if (from == "her own closed account") ledgerRefusesToBook("ACCOUNT_CLOSED") else ledgerBooks()
            return when (from) {
                "her own open EUR account" -> ledgerHasAccount(owner = anna)
                "John's account" -> ledgerHasAccount(owner = UUID.randomUUID().toString())
                "an account that does not exist" -> ledgerHasNoCustomerAccount()
                "her own closed account" -> ledgerHasAccount(owner = anna, status = "CLOSED", balanceMinor = 0)
                else -> error(from)
            }
        }

        private fun assertRefusedAtTheDoor(problem: JsonNode) {
            problem.has("transferId") shouldBe false
            ledger.findAll(anyRequestedFor(anyUrl())).size shouldBe 0
        }
    }

    @Nested
    @DisplayName("Rule 2: Must send only to an open customer account in the same currency")
    inner class Rule2 {
        private val anna = UUID.randomUUID().toString()

        @ParameterizedTest(name = "Anna sends from her EUR account to {0}: {1}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "John's open EUR account         | sent        | 201 | -",
                // Q3
                "another EUR account of her own  | sent        | 201 | -",
                "John's USD account              | REJECTED    | 422 | CURRENCY_MISMATCH",
                "John's closed EUR account       | REJECTED    | 422 | ACCOUNT_CLOSED",
                "an account that does not exist  | no transfer | 422 | ACCOUNT_NOT_FOUND",
                // the same answer as above
                "a fee account of the bank       | no transfer | 422 | ACCOUNT_NOT_FOUND",
                "the same account                | refused     | 400 | VALIDATION_FAILED",
            ],
        )
        fun sendsOnlyToAnOpenCustomerAccountInTheSameCurrency(
            to: String,
            outcome: String,
            status: Int,
            code: String?,
        ) {
            ledgerAnswersABookingTo(to)
            val annasAccount = ledgerHasAccount(owner = anna)
            val toAccount = if (to == "the same account") annasAccount else accountInTheLedger(to)

            val response = send(TestTokens.tokenFor(anna), annasAccount, toAccount, 5000)

            response.response.status shouldBe status
            val answer = body(response)
            answer.path("code").asString(null) shouldBe code
            when (outcome) {
                "sent" -> assertSent(response, annasAccount, toAccount)
                "REJECTED" -> assertKeptAsRejected(answer)
                "no transfer" -> assertAccountNotFound(answer, toAccount)
                "refused" -> assertRefusedAsInvalid(answer)
                else -> error(outcome)
            }
        }

        @Test
        @DisplayName(
            "The one where John closes his account after Anna's transfer was checked but before it is booked",
        )
        fun refusesTheBookingWhenJohnClosesHisAccountAfterTheCheck() {
            val annasAccount = ledgerHasAccount(owner = anna)
            val johnsAccount = ledgerHasAccount(owner = UUID.randomUUID().toString(), status = "OPEN")
            ledgerRefusesToBook("ACCOUNT_CLOSED")

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000)

            response.response.status shouldBe 422
            body(response).path("code").asString(null) shouldBe "ACCOUNT_CLOSED"
            assertKeptAsRejected(body(response))
        }

        /** Without a check of its own, this service would send Anna's money to the bank's fee account. */
        private fun ledgerAnswersABookingTo(to: String) =
            when (to) {
                "John's USD account" -> ledgerRefusesToBook("CURRENCY_MISMATCH")
                "John's closed EUR account" -> ledgerRefusesToBook("ACCOUNT_CLOSED")
                "an account that does not exist" -> ledgerRefusesToBook("ACCOUNT_NOT_FOUND")
                else -> ledgerBooks()
            }

        private fun accountInTheLedger(to: String): String {
            val john = UUID.randomUUID().toString()
            return when (to) {
                "John's open EUR account" -> ledgerHasAccount(owner = john)

                "another EUR account of her own" -> ledgerHasAccount(owner = anna)

                "John's USD account" -> ledgerHasAccount(owner = john, currency = "USD")

                "John's closed EUR account" -> ledgerHasAccount(owner = john, status = "CLOSED", balanceMinor = 0)

                // The ledger shows a service only customers' accounts (open-account.md Rule 8).
                "an account that does not exist", "a fee account of the bank" -> ledgerHasNoCustomerAccount()

                else -> error(to)
            }
        }
    }

    @Nested
    @DisplayName("Rule 3: Must send an amount greater than zero, and debit at most 1,000,000.00 with the fee")
    inner class Rule3 {
        // What Anna is debited, the amount with the fee, is tested in Rule 4.
        @ParameterizedTest(name = "{1} {2} from {0} account: {3}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "a EUR |      5000 | EUR | sent",
                // the smallest amount
                "a EUR |         1 | EUR | sent",
                "a EUR |         0 | EUR | refused",
                "a EUR |     -5000 | EUR | refused",
                // the largest amount: Anna is debited 1,000,000.00 with the fee
                "a EUR |  99999950 | EUR | sent",
                "a EUR |  99999951 | EUR | refused",
                // the same limit in USD
                "a USD |  99999951 | USD | refused",
                "a EUR |         - | EUR | refused",
                "a EUR |      5000 | -   | refused",
                "a EUR |      5000 | USD | REJECTED",
            ],
        )
        fun sendsMoreThanZeroAndDebitsAtMostAMillionWithTheFee(
            from: String,
            amountMinor: Long?,
            currency: String?,
            outcome: String,
        ) {
            val anna = UUID.randomUUID().toString()
            val john = UUID.randomUUID().toString()
            val accountCurrency = from.removePrefix("a ")
            val annasAccount = ledgerHasAccount(anna, accountCurrency, balanceMinor = 200_000_000)
            val johnsAccount = ledgerHasAccount(john, accountCurrency)
            if (outcome == "REJECTED") ledgerRefusesToBook("CURRENCY_MISMATCH") else ledgerBooks()

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, amountMinor, currency)

            val status = response.response.status
            val code = body(response).path("code").asString(null)
            when (outcome) {
                "sent" -> {
                    status shouldBe 201
                    assertSent(response, annasAccount, johnsAccount, amountMinor)
                    amountsBookedTo(johnsAccount) shouldBe listOf(amountMinor)
                }

                "refused" -> {
                    status shouldBe 400
                    code shouldBe "VALIDATION_FAILED"
                    assertRefusedAsInvalid(body(response))
                }

                "REJECTED" -> {
                    status shouldBe 422
                    code shouldBe "CURRENCY_MISMATCH"
                    assertKeptAsRejected(body(response))
                }

                else -> {
                    error(outcome)
                }
            }
        }

        @ParameterizedTest(name = "{0} cents: refused")
        @ValueSource(strings = ["50.5", "5000.0"])
        fun refusesAnAmountWithADecimalPoint(amountMinor: BigDecimal) {
            val anna = UUID.randomUUID().toString()
            val annasAccount = ledgerHasAccount(anna)
            val johnsAccount = ledgerHasAccount(owner = UUID.randomUUID().toString())
            ledgerBooks()

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, amountMinor)

            response.response.status shouldBe 400
            body(response).path("code").asString(null) shouldBe "VALIDATION_FAILED"
            assertRefusedAsInvalid(body(response))
        }

        /** The currency as it stands in the body: the number 1, and 1 as text. */
        @ParameterizedTest(name = "currency {0}: refused")
        @ValueSource(strings = ["1", "\"1\""])
        fun refusesACurrencyThatIsNotACode(currency: String) {
            val anna = UUID.randomUUID().toString()
            val annasAccount = ledgerHasAccount(anna, "USD")
            val johnsAccount = ledgerHasAccount(owner = UUID.randomUUID().toString(), "USD")
            ledgerBooks()

            val response =
                send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000, json.readTree(currency))

            response.response.status shouldBe 400
            body(response).path("code").asString(null) shouldBe "VALIDATION_FAILED"
            assertRefusedAsInvalid(body(response))
        }
    }

    @Nested
    @DisplayName("Rule 4: Must charge a flat fee on top of the amount")
    inner class Rule4 {
        private val anna = UUID.randomUUID().toString()
        private val john = UUID.randomUUID().toString()

        @BeforeEach
        fun ledgerKeepsBalances() = ledgerBooksWhatTheBalancesCover()

        @ParameterizedTest(name = "Anna holds {0} and sends {1}: {2}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "5050 | 5000 | COMPLETED | 201 | -                  | 0",
                // one cent short of the amount with the fee
                "5049 | 5000 | REJECTED  | 422 | INSUFFICIENT_FUNDS | 5049",
                // the fee is on top
                "5000 | 5000 | REJECTED  | 422 | INSUFFICIENT_FUNDS | 5000",
            ],
        )
        fun chargesTheFeeOnTopOfTheAmount(
            balanceMinor: Long,
            amountMinor: Long,
            outcome: String,
            status: Int,
            code: String?,
            balanceAfterMinor: Long,
        ) {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = balanceMinor)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, amountMinor)

            response.response.status shouldBe status
            body(response).path("code").asString(null) shouldBe code
            balances.of(annasAccount) shouldBe balanceAfterMinor
            when (outcome) {
                "COMPLETED" -> {
                    assertSent(response, annasAccount, johnsAccount, amountMinor)
                    postingsSent(annasAccount, johnsAccount) shouldContainExactlyInAnyOrder
                        listOf(
                            SentPosting("Anna", -5050, "EUR"),
                            SentPosting("John", 5000, "EUR"),
                            SentPosting("FEE EUR", 50, "EUR"),
                        )
                    feeShownIn(response) shouldBe 50L
                }

                "REJECTED" -> {
                    assertKeptAsRejected(body(response))
                    balances.of(johnsAccount) shouldBe 0L
                    feesCollected("EUR") shouldBe 0L
                }

                else -> {
                    error(outcome)
                }
            }
        }

        @Test
        @DisplayName(
            "The one where Anna holds 100.00 EUR and sends two transfers of 50.00 EUR at the same moment, " +
                "with different keys",
        )
        fun completesOnlyOneOfTwoTransfersThatTheBalanceDoesNotCoverTogether() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 10_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val sendFifty = Callable { send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000) }

            val responses =
                Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                    threads.invokeAll(listOf(sendFifty, sendFifty)).map { it.get() }
                }

            responses.map { it.response.status } shouldContainExactlyInAnyOrder listOf(201, 422)
            val rejected = body(responses.single { it.response.status == 422 })
            rejected.path("code").asString(null) shouldBe "INSUFFICIENT_FUNDS"
            assertKeptAsRejected(rejected)
            balances.of(annasAccount) shouldBe 4950L
            balances.of(johnsAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        @Test
        @DisplayName("The one where the fee for a USD transfer is 0.50 USD (Q6)")
        fun chargesTheSameFeeInUsd() {
            val annasAccount = ledgerHasAccount(anna, "USD", balanceMinor = 5050)
            val johnsAccount = ledgerHasAccount(john, "USD", balanceMinor = 0)

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000, "USD")

            response.response.status shouldBe 201
            postingsSent(annasAccount, johnsAccount) shouldContainExactlyInAnyOrder
                listOf(
                    SentPosting("Anna", -5050, "USD"),
                    SentPosting("John", 5000, "USD"),
                    SentPosting("FEE USD", 50, "USD"),
                )
            feeShownIn(response) shouldBe 50L
            body(response).required("currency").asString() shouldBe "USD"
        }

        @Test
        @DisplayName("The one where Anna holds 0.30 EUR, less than the fee, and sends all of it")
        fun chargesNoFeeWhenAnnaSendsAllOfABalanceBelowTheFee() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 30)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 30)

            response.response.status shouldBe 201
            assertSent(response, annasAccount, johnsAccount, 30)
            postingsSent(annasAccount, johnsAccount) shouldContainExactlyInAnyOrder
                listOf(SentPosting("Anna", -30, "EUR"), SentPosting("John", 30, "EUR"))
            balances.of(annasAccount) shouldBe 0L
            feeShownIn(response) shouldBe 0L
        }

        @Test
        @DisplayName("The one where Anna holds exactly 0.50 EUR, the same as the fee, and sends all of it")
        fun chargesNoFeeWhenAnnaSendsAllOfABalanceEqualToTheFee() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 50)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 50)

            response.response.status shouldBe 201
            assertSent(response, annasAccount, johnsAccount, 50)
            postingsSent(annasAccount, johnsAccount) shouldContainExactlyInAnyOrder
                listOf(SentPosting("Anna", -50, "EUR"), SentPosting("John", 50, "EUR"))
            balances.of(annasAccount) shouldBe 0L
            feeShownIn(response) shouldBe 0L
        }

        @Test
        @DisplayName("The one where Anna holds 0.30 EUR, less than the fee, and sends 0.20 EUR")
        fun chargesTheFeeWhenAnnaSendsOnlyPartOfABalanceBelowTheFee() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 30)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)

            val response = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 20)

            response.response.status shouldBe 422
            body(response).path("code").asString(null) shouldBe "INSUFFICIENT_FUNDS"
            assertKeptAsRejected(body(response))
            balances.of(annasAccount) shouldBe 30L
            balances.of(johnsAccount) shouldBe 0L
            feesCollected("EUR") shouldBe 0L
        }

        /** Every posting the ledger was asked to book. Any of the fee sub-accounts in a currency is "FEE" with it. */
        private fun postingsSent(
            annasAccount: String,
            johnsAccount: String,
        ): List<SentPosting> =
            ledger
                .findAll(postRequestedFor(urlEqualTo(BOOKINGS)))
                .flatMap { json.readTree(it.body).required("postings") }
                .map {
                    val name =
                        when (val account = it.required("accountId").asString()) {
                            annasAccount -> "Anna"
                            johnsAccount -> "John"
                            in FEE_ACCOUNTS.getValue("EUR") -> "FEE EUR"
                            in FEE_ACCOUNTS.getValue("USD") -> "FEE USD"
                            else -> account
                        }
                    SentPosting(name, it.required("amountMinor").longValue(), it.required("currency").asString())
                }

        /** Null when the answer shows no fee. */
        private fun feeShownIn(response: MvcTestResult): Long? = body(response).get("feeMinor")?.longValue()
    }

    @Nested
    @DisplayName("Rule 5: Must create at most one transfer per request key and customer")
    inner class Rule5 {
        private val anna = UUID.randomUUID().toString()
        private val john = UUID.randomUUID().toString()

        @BeforeEach
        fun ledgerKeepsBalances() = ledgerBooksWhatTheBalancesCover()

        // Before every row, Anna and John hold 200.00 EUR each, and Anna first sent key K1 to send 50.00 EUR to John.
        // That was T1: Anna 149.50, John 250.00, FEE 0.50. The last three columns are the balances after the row.
        @ParameterizedTest(name = "{0}, key {1}, {2} cents, {3} later: {4}")
        @CsvSource(
            delimiter = '|',
            value = [
                // a retry after a lost response
                "Anna | K1        | 5000 | PT0S  | first answer again        | 14950 | 25000 | 50",
                "Anna | K1        | 2000 | PT0S  | refused: key already used | 14950 | 25000 | 50",
                "Anna | K2        | 5000 | PT0S  | new transfer              | 9900  | 30000 | 100",
                // keys are separate per customer
                "John | K1        | 5000 | PT0S  | new transfer              | 19950 | 19950 | 100",
                "Anna | none      | 5000 | PT0S  | refused: no key           | 14950 | 25000 | 50",
                "Anna | empty     | 5000 | PT0S  | refused: no key           | 14950 | 25000 | 50",
                "Anna | spaces    | 5000 | PT0S  | refused: no key           | 14950 | 25000 | 50",
                // the longest key allowed, and one character more
                "Anna | 255 chars | 5000 | PT0S  | new transfer              | 9900  | 30000 | 100",
                "Anna | 256 chars | 5000 | PT0S  | refused: no key           | 14950 | 25000 | 50",
                // the key is forgotten
                "Anna | K1        | 5000 | PT24H | new transfer              | 9900  | 30000 | 100",
            ],
        )
        fun createsAtMostOneTransferPerKeyAndCustomer(
            customer: String,
            key: String,
            amountMinor: Long,
            later: Duration,
            outcome: String,
            annasBalanceMinor: Long,
            johnsBalanceMinor: Long,
            feesMinor: Long,
        ) {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 20_000)
            val k1 = UUID.randomUUID().toString()
            val first = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000, key = k1)
            assertSent(first, annasAccount, johnsAccount)
            first.response.getHeader(REPLAYED) shouldBe null
            val t1 = body(first).required("id").asString()
            clock.moveForward(later)

            val next =
                when (customer) {
                    "Anna" -> {
                        send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, amountMinor, key = keyOf(key, k1))
                    }

                    "John" -> {
                        send(TestTokens.tokenFor(john), johnsAccount, annasAccount, amountMinor, key = keyOf(key, k1))
                    }

                    else -> {
                        error(customer)
                    }
                }

            when (outcome) {
                "first answer again" -> assertRepeated(next, first)
                "refused: key already used" -> assertRefused(next, 422, "IDEMPOTENCY_KEY_REUSED")
                "refused: no key" -> assertRefused(next, 400, "VALIDATION_FAILED")
                "new transfer" -> assertNewTransfer(next)
                else -> error(outcome)
            }
            val created = if (outcome == "new transfer") listOf(body(next).required("id").asString()) else emptyList()
            bookingsAskedFor() shouldBe listOf(t1) + created
            balances.of(annasAccount) shouldBe annasBalanceMinor
            balances.of(johnsAccount) shouldBe johnsBalanceMinor
            feesCollected("EUR") shouldBe feesMinor
        }

        @Test
        @DisplayName(
            "The one where Anna's request and its retry arrive at the same moment. One transfer is created and " +
                "booked once, and both get the same answer",
        )
        fun createsOneTransferForARequestAndItsRetryAtTheSameMoment() {
            // The retry arrives while the ledger is still booking the first request.
            ledgerBooksWhatTheBalancesCover(afterMillis = 300)
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)

            val answers = sendFiftyAtTheSameMoment(times = 2, annasAccount, johnsAccount)

            answers.map { it.response.status } shouldBe listOf(201, 201)
            assertSent(answers[0], annasAccount, johnsAccount)
            body(answers[1]) shouldBe body(answers[0])
            answers.map { it.response.getHeader(REPLAYED) } shouldContainExactlyInAnyOrder listOf(null, "true")
            balances.of(annasAccount) shouldBe 14_950L
            balances.of(johnsAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        /** The proof "Parallel duplicates" of `test-rules.md`: more retries than an app would ever send at once. */
        @Test
        @DisplayName("20 identical requests at the same moment create one transfer, and it is booked once")
        fun createsOneTransferFor20IdenticalRequestsAtTheSameMoment() {
            ledgerBooksWhatTheBalancesCover(afterMillis = 300)
            // Enough for all 20, so the balance never hides a second booking.
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 200_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)

            val answers = sendFiftyAtTheSameMoment(times = 20, annasAccount, johnsAccount)

            answers.map { it.response.status } shouldBe List(20) { 201 }
            assertSent(answers[0], annasAccount, johnsAccount)
            answers.map(::body).toSet() shouldBe setOf(body(answers[0]))
            answers.count { it.response.getHeader(REPLAYED) == "true" } shouldBe 19
            balances.of(annasAccount) shouldBe 194_950L
            balances.of(johnsAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        @Test
        @DisplayName(
            "The one where Anna's first request with K3 is invalid (amount 0.00 EUR). She sends K3 again with " +
                "50.00 EUR, and the transfer is created, because an invalid request does not use up its key",
        )
        fun doesNotUseUpTheKeyOfAnInvalidRequest() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val k3 = UUID.randomUUID().toString()
            val invalid = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 0, key = k3)
            assertRefused(invalid, 400, "VALIDATION_FAILED")

            val sent = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000, key = k3)

            assertNewTransfer(sent)
            assertSent(sent, annasAccount, johnsAccount)
            balances.of(annasAccount) shouldBe 14_950L
            balances.of(johnsAccount) shouldBe 5000L
        }

        @Test
        @DisplayName("The one where a REJECTED transfer uses up its key, and Anna tries again with a new key (Q8)")
        fun usesUpTheKeyOfARejectedTransfer() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 5049)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val key = UUID.randomUUID().toString()
            val rejected = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000, key = key)
            rejected.response.status shouldBe 422
            body(rejected).path("code").asString(null) shouldBe "INSUFFICIENT_FUNDS"
            assertKeptAsRejected(body(rejected))
            // Money arrives, so the ledger would book it now.
            balances.open(annasAccount, 10_000)

            val repeat = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000, key = key)

            repeat.response.status shouldBe 422
            repeat.response.getHeader(REPLAYED) shouldBe "true"
            body(repeat) shouldBe body(rejected)
            bookingsAskedFor() shouldBe listOf(body(rejected).required("transferId").asString())
            balances.of(annasAccount) shouldBe 10_000L
            balances.of(johnsAccount) shouldBe 0L

            assertNewTransfer(send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000))
            balances.of(annasAccount) shouldBe 4950L
            balances.of(johnsAccount) shouldBe 5000L
        }

        /** Null when the request has no key. */
        private fun keyOf(
            name: String,
            k1: String,
        ): String? =
            when (name) {
                "K1" -> k1
                "K2" -> UUID.randomUUID().toString()
                "none" -> null
                "empty" -> ""
                "spaces" -> "   "
                "255 chars" -> UUID.randomUUID().toString().padEnd(255, 'k')
                "256 chars" -> UUID.randomUUID().toString().padEnd(256, 'k')
                else -> error(name)
            }

        private fun assertRepeated(
            response: MvcTestResult,
            first: MvcTestResult,
        ) {
            response.response.status shouldBe 201
            response.response.getHeader(REPLAYED) shouldBe "true"
            response.response.getHeader(HttpHeaders.LOCATION) shouldBe first.response.getHeader(HttpHeaders.LOCATION)
            body(response) shouldBe body(first)
        }

        private fun assertRefused(
            response: MvcTestResult,
            status: Int,
            code: String,
        ) {
            response.response.status shouldBe status
            body(response).path("code").asString(null) shouldBe code
            body(response).has("id") shouldBe false
            body(response).has("transferId") shouldBe false
            response.response.getHeader(HttpHeaders.LOCATION) shouldBe null
        }

        /** Anna's request for 50.00 EUR and its retries, all with the same key. */
        private fun sendFiftyAtTheSameMoment(
            times: Int,
            fromAccount: String,
            toAccount: String,
        ): List<MvcTestResult> {
            val key = UUID.randomUUID().toString()
            val sameMoment = CyclicBarrier(times)
            val sendFifty =
                Callable {
                    sameMoment.await(10, TimeUnit.SECONDS)
                    send(TestTokens.tokenFor(anna), fromAccount, toAccount, 5000, key = key)
                }
            return Executors.newVirtualThreadPerTaskExecutor().use { clients ->
                clients.invokeAll(List(times) { sendFifty }).map { it.get(30, TimeUnit.SECONDS) }
            }
        }

        private fun assertNewTransfer(response: MvcTestResult) {
            response.response.status shouldBe 201
            response.response.getHeader(REPLAYED) shouldBe null
            body(response).required("state").asString() shouldBe "COMPLETED"
        }
    }

    @Nested
    @DisplayName("Rule 6: Must not treat a late answer from the ledger as a failure")
    inner class Rule6 {
        private val anna = UUID.randomUUID().toString()
        private val john = UUID.randomUUID().toString()
        private val key = UUID.randomUUID().toString()

        /** What the ledger does whenever it is not down or late. */
        @BeforeEach
        fun ledgerKeepsBalances() = ledgerBooksWhatTheBalancesCover()

        // Anna sends 50.00 EUR to John, who holds nothing. She holds 200.00 EUR, or 50.49 EUR where the ledger refuses.
        // The last three columns are the balances at the end: Anna, John, FEE.
        @ParameterizedTest(name = "{0}, {1}, Anna holds {2} cents: first {3}, finally {4}")
        @CsvSource(
            delimiter = '|',
            value = [
                "booked        | answer in time   | 20000 | COMPLETED               | COMPLETED | 14950 | 5000 | 50",
                "refused       | answer in time   | 5049  | REJECTED                | REJECTED  | 5049  | 0    | 0",
                // the recovery job asks again with the same transfer
                "booked        | answer too late  | 20000 | PENDING                 | COMPLETED | 14950 | 5000 | 50",
                "not booked    | answer too late  | 20000 | PENDING                 | COMPLETED | 14950 | 5000 | 50",
                "not booked    | ledger is down   | 20000 | PENDING                 | COMPLETED | 14950 | 5000 | 50",
                "not booked    | ledger is down   | 5049  | PENDING                 | REJECTED  | 5049  | 0    | 0",
                // Anna sends it again with the same key, as a new request
                "not asked for | ledger was down  | 20000 | temporarily unavailable | COMPLETED | 14950 | 5000 | 50",
                "not asked for | ledger was down  | 5049  | temporarily unavailable | REJECTED  | 5049  | 0    | 0",
            ],
        )
        fun finishesATransferWhateverHappensToItsBooking(
            booking: String,
            answer: String,
            balanceMinor: Long,
            firstAnswer: String,
            finalState: String,
            annasBalanceMinor: Long,
            johnsBalanceMinor: Long,
            feesMinor: Long,
        ) {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = balanceMinor)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val outage = outage(booking, answer)

            val first = sendFifty(annasAccount, johnsAccount)

            assertAnswered(first, firstAnswer)
            first.response.getHeader(REPLAYED) shouldBe null
            if (firstAnswer == "PENDING") ledgerHasSeen(first)
            outage?.let(ledger::removeStub)
            if (firstAnswer == "PENDING") recoveryJobFinishes(first, annasAccount, johnsAccount)
            val last = sendFifty(annasAccount, johnsAccount)
            assertAnswered(last, finalState)
            if (firstAnswer == "temporarily unavailable") {
                last.response.getHeader(REPLAYED) shouldBe null
            } else {
                last.response.getHeader(REPLAYED) shouldBe "true"
                idOf(last) shouldBe idOf(first)
            }
            bookingsAskedFor().toSet() shouldBe setOf(idOf(last))
            balances.booked() shouldBe if (finalState == "COMPLETED") listOf(idOf(last)) else emptyList()
            balances.of(annasAccount) shouldBe annasBalanceMinor
            balances.of(johnsAccount) shouldBe johnsBalanceMinor
            feesCollected("EUR") shouldBe feesMinor
        }

        @Test
        @DisplayName(
            "The one where Anna's transfer is PENDING, and before the recovery job retries it she sends all her " +
                "money elsewhere. The retry is refused as \"insufficient funds\", and the transfer ends REJECTED " +
                "with nothing booked",
        )
        fun rejectsAPendingTransferWhenTheMoneyIsGone() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 5050)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val marysAccount = ledgerHasAccount(owner = UUID.randomUUID().toString(), balanceMinor = 0)
            val outage = ledgerIsDownFor(post(BOOKINGS))
            val pending = sendFifty(annasAccount, johnsAccount)
            assertAnswered(pending, "PENDING")
            // From here on, only the booking of this transfer fails.
            val outageForIt = ledgerIsDownFor(post(BOOKINGS).withHeader(IDEMPOTENCY_KEY, equalTo(idOf(pending))))
            ledger.removeStub(outage)
            val elsewhere = send(TestTokens.tokenFor(anna), annasAccount, marysAccount, 5000)
            assertAnswered(elsewhere, "COMPLETED")
            balances.of(annasAccount) shouldBe 0L

            ledger.removeStub(outageForIt)
            recoveryJobFinishes(pending, annasAccount, johnsAccount)

            val last = sendFifty(annasAccount, johnsAccount)
            assertAnswered(last, "REJECTED")
            idOf(last) shouldBe idOf(pending)
            balances.booked() shouldBe listOf(idOf(elsewhere))
            balances.of(annasAccount) shouldBe 0L
            balances.of(johnsAccount) shouldBe 0L
            balances.of(marysAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        @Test
        @DisplayName(
            "The one where the recovery job and Anna's own retry with K1 run at the same moment for a PENDING " +
                "transfer. It is booked once",
        )
        fun booksOnceWhenTheRecoveryJobAndARetryRunAtTheSameMoment() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val outage = ledgerIsDownFor(post(BOOKINGS))
            val pending = sendFifty(annasAccount, johnsAccount)
            assertAnswered(pending, "PENDING")
            // The ledger books at once and answers half a second later. In between, the job waits for the answer.
            ledgerBooksWhatTheBalancesCover(afterMillis = 500)
            ledger.removeStub(outage)
            whileTimePasses().until { balances.booked().isNotEmpty() }

            val retry = sendFifty(annasAccount, johnsAccount)

            idOf(retry) shouldBe idOf(pending)
            retry.response.getHeader(REPLAYED) shouldBe "true"
            recoveryJobFinishes(pending, annasAccount, johnsAccount)
            val last = sendFifty(annasAccount, johnsAccount)
            assertAnswered(last, "COMPLETED")
            idOf(last) shouldBe idOf(pending)
            // Once by the first request and once by the job, never by Anna's retry.
            bookingsAskedFor() shouldBe listOf(idOf(pending), idOf(pending))
            balances.booked() shouldBe listOf(idOf(pending))
            balances.of(annasAccount) shouldBe 14_950L
            balances.of(johnsAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        @Test
        @DisplayName(
            "The one where John closes his account while Anna's transfer to him is PENDING and was not booked. The " +
                "retry is refused as \"account closed\" and the transfer ends REJECTED",
        )
        fun rejectsAPendingTransferWhenTheReceiverHasClosedTheAccount() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val outage = ledgerIsDownFor(post(BOOKINGS))
            val pending = sendFifty(annasAccount, johnsAccount)
            assertAnswered(pending, "PENDING")

            ledgerRefusesToBook("ACCOUNT_CLOSED")
            ledger.removeStub(outage)
            recoveryJobFinishes(pending, annasAccount, johnsAccount)

            val last = sendFifty(annasAccount, johnsAccount)
            last.response.status shouldBe 422
            body(last).path("code").asString(null) shouldBe "ACCOUNT_CLOSED"
            idOf(last) shouldBe idOf(pending)
            balances.booked() shouldBe emptyList()
            balances.of(annasAccount) shouldBe 20_000L
            balances.of(johnsAccount) shouldBe 0L
            feesCollected("EUR") shouldBe 0L
        }

        @Test
        @DisplayName(
            "The one where Anna's transfer T1 is COMPLETED, the ledger goes down, and she sends the same request " +
                "with K1 again. She gets T1, COMPLETED, marked as a repeat",
        )
        fun answersARepeatWhileTheLedgerIsDown() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val t1 = sendFifty(annasAccount, johnsAccount)
            assertAnswered(t1, "COMPLETED")
            ledgerIsDownFor(any(urlMatching(EVERYTHING_INTERNAL)))

            val repeat = sendFifty(annasAccount, johnsAccount)

            assertAnswered(repeat, "COMPLETED")
            repeat.response.getHeader(REPLAYED) shouldBe "true"
            body(repeat) shouldBe body(t1)
            bookingsAskedFor() shouldBe listOf(idOf(t1))
            balances.of(annasAccount) shouldBe 14_950L
            balances.of(johnsAccount) shouldBe 5000L
        }

        /** Always with the same key, so every request after the first is a repeat. */
        private fun sendFifty(
            fromAccount: String,
            toAccount: String,
        ) = send(TestTokens.tokenFor(anna), fromAccount, toAccount, 5000, key = key)

        /** Null when the ledger answers in time. */
        private fun outage(
            booking: String,
            answer: String,
        ): StubMapping? =
            when (answer) {
                "answer in time" -> null
                "answer too late" -> ledgerAnswersTooLate(books = booking == "booked")
                "ledger is down" -> ledgerIsDownFor(post(BOOKINGS))
                "ledger was down" -> ledgerIsDownFor(any(urlMatching(EVERYTHING_INTERNAL)))
                else -> error(answer)
            }

        private fun assertAnswered(
            response: MvcTestResult,
            expected: String,
        ) {
            val code = body(response).path("code").asString(null)
            val state = body(response).path("state").asString(null)
            Triple(response.response.status, state, code) shouldBe
                when (expected) {
                    "COMPLETED" -> Triple(201, "COMPLETED", null)
                    "PENDING" -> Triple(202, "PENDING", null)
                    "REJECTED" -> Triple(422, null, "INSUFFICIENT_FUNDS")
                    "temporarily unavailable" -> Triple(503, null, "TEMPORARILY_UNAVAILABLE")
                    else -> error(expected)
                }
            if (expected == "temporarily unavailable") {
                body(response).has("transferId") shouldBe false
                bookingsAskedFor() shouldBe emptyList()
            }
        }

        /** A rejected transfer is named by the problem, any other one by itself. */
        private fun idOf(response: MvcTestResult): String =
            body(response).let { it.get("id") ?: it.required("transferId") }.asString()

        /** A late answer may still be on its way, and must not be taken for a question of the recovery job. */
        private fun ledgerHasSeen(first: MvcTestResult) {
            await().atMost(RECOVERY).until { bookingsAskedFor().contains(idOf(first)) }
        }

        /**
         * First the ledger must be asked again while Anna does nothing: only the recovery job may do that (Q16). Then
         * her repeats show when it has finished.
         */
        private fun recoveryJobFinishes(
            pending: MvcTestResult,
            fromAccount: String,
            toAccount: String,
        ) {
            whileTimePasses("the recovery job asks the ledger again").until {
                bookingsAskedFor().count { it == idOf(pending) } > 1
            }
            whileTimePasses("the recovery job finishes the transfer").until {
                sendFifty(fromAccount, toAccount).response.status != 202
            }
        }
    }

    @Nested
    @DisplayName("Rule 7: Must show a transfer only to its sender")
    inner class Rule7 {
        private val anna = UUID.randomUUID().toString()
        private val john = UUID.randomUUID().toString()

        @BeforeEach
        fun ledgerKeepsBalances() = ledgerBooksWhatTheBalancesCover()

        // T1 is Anna's transfer of 50.00 EUR to John, with the fee of 0.50 EUR.
        @ParameterizedTest(name = "{0} asks for {1}: {2}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "Anna               | T1, which she sent             | shown              | 200 | -",
                "John, the receiver | T1                             | transfer not found | 404 | TRANSFER_NOT_FOUND",
                // the same answer as above
                "John               | a transfer that does not exist | transfer not found | 404 | TRANSFER_NOT_FOUND",
            ],
        )
        fun showsATransferOnlyToItsSender(
            whoAsks: String,
            transfer: String,
            outcome: String,
            status: Int,
            code: String?,
        ) {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val sent = body(send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000))
            val t1 = sent.required("id").asString()
            val id = if (transfer == "a transfer that does not exist") UUID.randomUUID().toString() else t1

            val response = lookUp(if (whoAsks == "Anna") anna else john, id)

            response.response.status shouldBe status
            val answer = body(response)
            answer.path("code").asString(null) shouldBe code
            when (outcome) {
                "shown" -> assertShown(answer, sent, annasAccount, johnsAccount)
                "transfer not found" -> assertNotFound(answer, id)
                else -> error(outcome)
            }
            // Looking moves no money.
            bookingsAskedFor() shouldBe listOf(t1)
            balances.of(annasAccount) shouldBe 14_950L
            balances.of(johnsAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        @Test
        @DisplayName(
            "The one where Anna's transfer was PENDING and the recovery job has completed it. Anna looks it up and " +
                "sees COMPLETED",
        )
        fun showsThatTheRecoveryJobHasCompletedAPendingTransfer() {
            val annasAccount = ledgerHasAccount(anna, balanceMinor = 20_000)
            val johnsAccount = ledgerHasAccount(john, balanceMinor = 0)
            val outage = ledgerIsDownFor(post(BOOKINGS))
            val pending = send(TestTokens.tokenFor(anna), annasAccount, johnsAccount, 5000)
            pending.response.status shouldBe 202
            body(pending).required("state").asString() shouldBe "PENDING"
            val id = body(pending).required("id").asString()

            ledger.removeStub(outage)
            whileTimePasses("Anna sees that the recovery job has completed it").untilAsserted {
                val lookUp = lookUp(anna, id)
                lookUp.response.status to body(lookUp).path("state").asString(null) shouldBe (200 to "COMPLETED")
            }

            balances.booked() shouldBe listOf(id)
            balances.of(annasAccount) shouldBe 14_950L
            balances.of(johnsAccount) shouldBe 5000L
            feesCollected("EUR") shouldBe 50L
        }

        private fun lookUp(
            customer: String,
            id: String,
        ): MvcTestResult =
            mvc
                .get()
                .uri("/api/v1/transfers/$id")
                .headers { it.setBearerAuth(TestTokens.tokenFor(customer)) }
                .exchange()

        private fun assertShown(
            transfer: JsonNode,
            sent: JsonNode,
            fromAccount: String,
            toAccount: String,
        ) {
            transfer.required("fromAccountId").asString() shouldBe fromAccount
            transfer.required("toAccountId").asString() shouldBe toAccount
            transfer.required("amountMinor").longValue() shouldBe 5000L
            transfer.required("feeMinor").longValue() shouldBe 50L
            transfer.required("currency").asString() shouldBe "EUR"
            transfer.required("state").asString() shouldBe "COMPLETED"
            // The same as when she sent it, the time it was created included.
            transfer shouldBe sent
        }

        /** Only the id John asked for may differ, so he cannot tell Anna's transfer from a missing one. */
        private fun assertNotFound(
            problem: JsonNode,
            id: String,
        ) {
            problem.required("detail").asString() shouldBe "Transfer $id was not found"
            val missing = UUID.randomUUID().toString()
            problem.toString().replace(id, missing) shouldBe body(lookUp(john, missing)).toString()
        }
    }

    /** A minute passes at every look, because the pauses of the recovery job grow (Q10). */
    private fun whileTimePasses(until: String = "the recovery job books") =
        await(until).atMost(RECOVERY).pollInterval(Duration.ofMillis(100)).conditionEvaluationListener {
            clock.moveForward(Duration.ofMinutes(1))
        }

    private fun feesCollected(currency: String): Long = FEE_ACCOUNTS.getValue(currency).sumOf(balances::of)

    private fun assertSent(
        response: MvcTestResult,
        fromAccount: String,
        toAccount: String,
        amountMinor: Long? = 5000,
    ) {
        val transfer = body(response)
        val id = transfer.required("id").asString()
        transfer.required("state").asString() shouldBe "COMPLETED"
        transfer.required("fromAccountId").asString() shouldBe fromAccount
        transfer.required("toAccountId").asString() shouldBe toAccount
        transfer.required("amountMinor").longValue() shouldBe amountMinor
        transfer.required("currency").asString() shouldBe "EUR"
        response.response.getHeader(HttpHeaders.LOCATION) shouldBe "/api/v1/transfers/$id"
        bookingsAskedFor() shouldBe listOf(id)
    }

    private fun assertAccountNotFound(
        problem: JsonNode,
        account: String,
    ) {
        // Only the id the caller sent may differ, so John's account cannot be told from a missing one.
        problem.required("detail").asString() shouldBe "Account $account was not found"
        problem.has("transferId") shouldBe false
        bookingsAskedFor() shouldBe emptyList()
    }

    /** A rejected transfer exists, and Anna can look it up by this id (Q2). */
    private fun assertKeptAsRejected(problem: JsonNode) {
        val id = problem.required("transferId").asString()
        UUID.fromString(id).toString() shouldBe id
    }

    private fun assertRefusedAsInvalid(problem: JsonNode) {
        problem.has("transferId") shouldBe false
        bookingsAskedFor() shouldBe emptyList()
    }

    /** Sends no header for a [token] or a [key] that is null, and leaves out an amount or a currency that is null. */
    private fun send(
        token: String?,
        fromAccount: String,
        toAccount: String,
        amountMinor: Number?,
        currency: Any? = "EUR",
        key: String? = UUID.randomUUID().toString(),
    ): MvcTestResult {
        val transfer =
            json.createObjectNode().put("fromAccountId", fromAccount).put("toAccountId", toAccount)
        amountMinor?.let { transfer.putPOJO("amountMinor", it) }
        currency?.let { transfer.putPOJO("currency", it) }
        val headers = HttpHeaders()
        token?.let(headers::setBearerAuth)
        key?.let { headers[IDEMPOTENCY_KEY] = it }
        return mvc
            .post()
            .uri("/api/v1/transfers")
            .headers(headers)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(transfer))
            .exchange()
    }

    /** An empty answer, such as Spring's own 401, reads as a body without fields. */
    private fun body(response: MvcTestResult): JsonNode =
        response.response.contentAsByteArray.let { if (it.isEmpty()) json.createObjectNode() else json.readTree(it) }

    /** A customer's account in the ledger, as `open-account.md` Rule 8 shows it to a service. */
    private fun ledgerHasAccount(
        owner: String,
        currency: String = "EUR",
        status: String = "OPEN",
        balanceMinor: Long = 10_000,
    ): String {
        val id = UUID.randomUUID().toString()
        balances.open(id, balanceMinor)
        ledger.stubFor(
            get(
                "/internal/customer-accounts/$id",
            ).withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE)).willReturn(
                okJson(
                    """
                    {"id": "$id", "ownerId": "$owner", "currency": "$currency", "status": "$status",
                     "availableBalanceMinor": $balanceMinor}
                    """,
                ),
            ),
        )
        return id
    }

    private fun ledgerHasNoCustomerAccount(): String {
        val id = UUID.randomUUID().toString()
        ledger.stubFor(
            get("/internal/customer-accounts/$id")
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                .willReturn(problem(404, "ACCOUNT_NOT_FOUND")),
        )
        return id
    }

    /** The bank's fee sub-accounts in [currency] (`book-journal-entry.md` Q5). */
    private fun ledgerHasFeeAccounts(
        currency: String,
        ids: List<String>,
    ) {
        ids.forEach { balances.open(it, 0) }
        ledger.stubFor(
            get(urlPathEqualTo("/internal/accounts"))
                .withQueryParam("kind", equalTo("FEE"))
                .withQueryParam("currency", equalTo(currency))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                .willReturn(okJson(json.writeValueAsString(mapOf("items" to ids.map { mapOf("id" to it) })))),
        )
    }

    /** Books or refuses as the balances decide, unlike [ledgerBooks] and [ledgerRefusesToBook]. */
    private fun ledgerBooksWhatTheBalancesCover(afterMillis: Int = 0) {
        ledger.stubFor(
            post(BOOKINGS).withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE)).willReturn(
                okJson("""{"id": "${UUID.randomUUID()}", "bookedAt": "2026-12-28T09:00:00Z", "postings": []}""")
                    .withStatus(201)
                    .withFixedDelay(afterMillis)
                    .withTransformers(LedgerBalances.NAME),
            ),
        )
    }

    /**
     * After 1.8 seconds: too late for the 1.5 seconds that a customer's request waits (send-transfer.md Q16). It comes
     * before every other answer until it is removed.
     */
    private fun ledgerAnswersTooLate(books: Boolean): StubMapping {
        val answer =
            if (books) {
                okJson("{}").withStatus(201).withTransformers(LedgerBalances.NAME)
            } else {
                aResponse().withStatus(503)
            }
        return ledger.stubFor(post(BOOKINGS).atPriority(1).willReturn(answer.withFixedDelay(1800)))
    }

    /** Drops the connection without an answer, before every other answer until it is removed. */
    private fun ledgerIsDownFor(requests: MappingBuilder): StubMapping =
        ledger.stubFor(requests.atPriority(1).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)))

    private fun ledgerBooks() {
        ledger.stubFor(
            post(BOOKINGS).withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE)).willReturn(
                okJson("""{"id": "${UUID.randomUUID()}", "bookedAt": "2026-12-28T09:00:00Z", "postings": []}""")
                    .withStatus(201),
            ),
        )
    }

    private fun ledgerRefusesToBook(code: String) {
        ledger.stubFor(
            post(BOOKINGS)
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                .willReturn(problem(422, code)),
        )
    }

    /** The `Idempotency-Key` of every booking the ledger was asked for: the transfer's id, so a retry books once. */
    private fun bookingsAskedFor(): List<String> =
        ledger.findAll(postRequestedFor(urlEqualTo(BOOKINGS))).map { it.getHeader(IDEMPOTENCY_KEY) }

    /** What the ledger was asked to book to [account]. */
    private fun amountsBookedTo(account: String): List<Long> =
        ledger
            .findAll(postRequestedFor(urlEqualTo(BOOKINGS)))
            .flatMap { json.readTree(it.body).required("postings") }
            .filter { it.required("accountId").asString() == account }
            .map { it.required("amountMinor").longValue() }

    companion object {
        private const val IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val REPLAYED = "Idempotent-Replayed"
        private const val BOOKINGS = "/internal/bookings"
        private const val EVERYTHING_INTERNAL = "/internal/.*"
        private const val SERVICE_SIGN_IN = "/realms/ledger-payments/protocol/openid-connect/token"
        private const val SERVICE_TOKEN = "transfers-service-token"

        /** The service asks the ledger as itself, never with Anna's token (`open-account.md` Q11). */
        private const val AS_THE_SERVICE = "Bearer $SERVICE_TOKEN"

        /** How long a test waits for the recovery job, in real time. */
        private val RECOVERY = Duration.ofSeconds(5)

        /** The same in every test, as in the ledger, where a migration creates them. */
        private val FEE_ACCOUNTS = listOf("EUR", "USD").associateWith { List(8) { UUID.randomUUID().toString() } }

        private val balances = LedgerBalances()

        private val ledger = WireMockServer(options().dynamicPort().extensions(balances)).apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun addresses(registry: DynamicPropertyRegistry) {
            registry.add("ledger-service.url") { ledger.baseUrl() }
            registry.add("spring.security.oauth2.client.provider.keycloak.token-uri") { ledger.url(SERVICE_SIGN_IN) }
        }
    }
}

private fun problem(
    status: Int,
    code: String,
) = aResponse()
    .withStatus(status)
    .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
    .withBody(
        """
        {"title": "Refused", "status": $status, "detail": "Refused", "instance": "/internal", "code": "$code"}
        """,
    )

private data class SentPosting(
    val account: String,
    val amountMinor: Long,
    val currency: String,
)

/**
 * The balances of the stand-in ledger. It books all postings of a request or none, one request at a time, and never
 * takes an account below zero (`book-journal-entry.md` Rule 3). A repeated request books nothing more (its Rule 5).
 */
private class LedgerBalances : ResponseDefinitionTransformerV2 {
    private val json = JsonMapper()
    private val minorOf = mutableMapOf<String, Long>()
    private val booked = mutableListOf<String>()

    override fun getName() = NAME

    override fun applyGlobally() = false

    @Synchronized
    fun open(
        account: String,
        minor: Long,
    ) {
        minorOf[account] = minor
    }

    @Synchronized
    fun of(account: String): Long = minorOf.getValue(account)

    /** The `Idempotency-Key` of every booking, in order. */
    @Synchronized
    fun booked(): List<String> = booked.toList()

    @Synchronized
    fun forget() {
        minorOf.clear()
        booked.clear()
    }

    @Synchronized
    override fun transform(serveEvent: ServeEvent): ResponseDefinition {
        val key = serveEvent.request.getHeader("Idempotency-Key")
        val refused = key !in booked && !book(key, serveEvent)
        return if (refused) problem(422, "INSUFFICIENT_FUNDS").build() else serveEvent.responseDefinition
    }

    /** False when an account does not cover its posting. Then nothing is booked. */
    private fun book(
        key: String,
        serveEvent: ServeEvent,
    ): Boolean {
        val after =
            json.readTree(serveEvent.request.body).required("postings").associate {
                val account = it.required("accountId").asString()
                account to of(account) + it.required("amountMinor").longValue()
            }
        if (after.values.any { it < 0 }) return false
        minorOf += after
        booked += key
        return true
    }

    companion object {
        const val NAME = "ledger-balances"
    }
}
