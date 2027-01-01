package io.github.alexandervoyuev.ledgerpayments.transfers.acceptance

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2
import com.github.tomakehurst.wiremock.http.Fault
import com.github.tomakehurst.wiremock.http.ResponseDefinition
import com.github.tomakehurst.wiremock.stubbing.ServeEvent
import com.github.tomakehurst.wiremock.stubbing.StubMapping
import io.github.alexandervoyuev.ledgerpayments.transfers.KafkaTestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.TestClock
import io.github.alexandervoyuev.ledgerpayments.transfers.TestTokens
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.shouldBe
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.slf4j.LoggerFactory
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
import tools.jackson.databind.node.ObjectNode
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Acceptance tests for `docs/specs/reverse-transfer.md`. WireMock stands in for `ledger-service` and Keycloak. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(
    TestcontainersConfiguration::class,
    KafkaTestcontainersConfiguration::class,
    TestTokens::class,
    TestClock::class,
)
class ReverseTransferIT(
    @Autowired private val mvc: MockMvcTester,
    @Autowired private val json: JsonMapper,
    @Autowired private val clock: TestClock.MovableClock,
) {
    private val anna = UUID.randomUUID().toString()
    private val john = UUID.randomUUID().toString()
    private val officer = UUID.randomUUID().toString()

    @BeforeEach
    fun forgetEarlierTests() {
        ledger.resetAll()
        balances.forget()
        ledger.stubFor(
            post(SERVICE_SIGN_IN).willReturn(
                okJson("""{"access_token": "$SERVICE_TOKEN", "token_type": "Bearer", "expires_in": 300}"""),
            ),
        )
        ledger.stubFor(
            get(urlPathEqualTo("/internal/accounts"))
                .withQueryParam("kind", equalTo("FEE"))
                .withQueryParam("currency", equalTo("EUR"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                .willReturn(okJson("""{"items": [{"id": "$FEE_ACCOUNT"}]}""")),
        )
        listOf(BOOKINGS, REVERSALS).forEach {
            ledger.stubFor(
                post(it).withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE)).willReturn(
                    booked(),
                ),
            )
        }
    }

    @Nested
    @DisplayName("Rule 1: Must let only a bank officer reverse a transfer")
    inner class Rule1 {
        // The mirrored postings are the ledger's work (reverse-journal-entry.md Rule 1). It gets only the id.
        @ParameterizedTest(name = "{0} asks to reverse T1: {1}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "a bank officer                             | reversed | 201 | -                  | REVERSED",
                "Anna, the sender                           | refused  | 403 | MISSING_PERMISSION | COMPLETED",
                // the officer's permission and any permission of a customer
                "an officer's sign-in with transfers:read   | refused  | 403 | MISSING_PERMISSION | COMPLETED",
                "an officer's sign-in with transfers:write  | refused  | 403 | MISSING_PERMISSION | COMPLETED",
                "an officer's sign-in with accounts:read    | refused  | 403 | MISSING_PERMISSION | COMPLETED",
                "an officer's sign-in with accounts:write   | refused  | 403 | MISSING_PERMISSION | COMPLETED",
                // the officer's permission and the permission to book in the ledger
                "an officer's sign-in with ledger:book      | refused  | 403 | MISSING_PERMISSION | COMPLETED",
                "someone not signed in                      | refused  | 401 | UNAUTHENTICATED    | COMPLETED",
                "someone with an invalid token              | refused  | 401 | UNAUTHENTICATED    | COMPLETED",
            ],
        )
        fun letsOnlyABankOfficerReverseATransfer(
            whoAsks: String,
            outcome: String,
            status: Int,
            code: String?,
            state: String,
        ) {
            val t1 = annaSendsJohnFifty()

            val response = reverse(tokenOf(whoAsks), t1)

            response.response.status shouldBe status
            body(response).path("code").asString(null) shouldBe code
            if (outcome == "reversed") {
                body(response).required("id").asString() shouldBe t1
                body(response).required("state").asString() shouldBe state
            }
            reversalsAskedFor() shouldBe if (outcome == "reversed") listOf(t1) else emptyList()
            // Nothing but the transfer itself was ever booked.
            bookingsAskedFor() shouldBe listOf(t1)
            body(lookUp(TestTokens.tokenFor(anna), t1)).required("state").asString() shouldBe state
        }

        @Test
        @DisplayName(
            "Counter-example: The one where Anna, without the officer's permission, asks to reverse a transfer that " +
                "does not exist. She is refused as \"missing permission\", the same answer as for T1, so she cannot " +
                "find out which transfers exist",
        )
        fun givesAnnaTheSameAnswerForATransferThatDoesNotExist() {
            val t1 = annaSendsJohnFifty()
            val missing = UUID.randomUUID().toString()

            val response = reverse(TestTokens.tokenFor(anna), missing)

            response.response.status shouldBe 403
            body(response).path("code").asString(null) shouldBe "MISSING_PERMISSION"
            // Only the id that she asked for may differ.
            body(response).toString().replace(missing, t1) shouldBe
                body(reverse(TestTokens.tokenFor(anna), t1)).toString()
            reversalsAskedFor() shouldBe emptyList()
        }

        @Test
        @DisplayName(
            "The one where a bank officer looks up T1 by its id. They see it as Anna does, and also every " +
                "reversal asked for, with its state, officer, time and reason. A sign-in with the officer's " +
                "permission and any permission of a customer does not see T1 as an officer",
        )
        fun showsAnOfficerTheTransferAndItsReversals() {
            val t1 = annaSendsJohnFifty()
            assertOfficerSeesItAsAnnaDoes(t1)
            reversalsShownToTheOfficer(t1) shouldBe emptyList()

            val before = clock.instant().truncatedTo(ChronoUnit.MICROS)
            reverse(TestTokens.officerTokenFor(officer), t1, reason = REASON).response.status shouldBe 201
            val after = clock.instant()

            assertOfficerSeesItAsAnnaDoes(t1)
            val reversal = reversalsShownToTheOfficer(t1).single()
            reversal.required("state").asString() shouldBe "DONE"
            reversal.required("officerId").asString() shouldBe officer
            reversal.required("reason").asString() shouldBe REASON
            Instant.parse(reversal.required("requestedAt").asString()).shouldBeBetween(before, after)

            assertDoesNotSeeItAsAnOfficer("transfers:read", t1, 404, "TRANSFER_NOT_FOUND")
            assertDoesNotSeeItAsAnOfficer("transfers:write", t1, 403, "MISSING_PERMISSION")
            assertDoesNotSeeItAsAnOfficer("accounts:read", t1, 403, "MISSING_PERMISSION")
            assertDoesNotSeeItAsAnOfficer("accounts:write", t1, 403, "MISSING_PERMISSION")
        }

        private fun tokenOf(whoAsks: String): String? =
            when (whoAsks) {
                "a bank officer" -> TestTokens.officerTokenFor(officer)
                "Anna, the sender" -> TestTokens.tokenFor(anna)
                "someone not signed in" -> null
                "someone with an invalid token" -> TestTokens.officerTokenSignedByAnotherKeyFor(officer)
                else -> TestTokens.officerTokenWith(whoAsks.substringAfter("an officer's sign-in with "), officer)
            }

        private fun assertOfficerSeesItAsAnnaDoes(id: String) {
            val shown = lookUp(TestTokens.officerTokenFor(officer), id)
            shown.response.status shouldBe 200
            val withoutReversals = (body(shown) as ObjectNode).apply { remove("reversals") }
            withoutReversals shouldBe body(lookUp(TestTokens.tokenFor(anna), id))
        }

        /** What such a sign-in may do as a customer stays (sign-in.md Q14), and as a customer it did not send T1. */
        private fun assertDoesNotSeeItAsAnOfficer(
            customerPermission: String,
            id: String,
            status: Int,
            code: String,
        ) {
            val response = lookUp(TestTokens.officerTokenWith(customerPermission, officer), id)
            response.response.status to body(response).path("code").asString(null) shouldBe (status to code)
        }
    }

    @Nested
    @DisplayName("Rule 2: Must reverse only a completed transfer")
    inner class Rule2 {
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "COMPLETED                              | reversed                | 201 | -                       | 1",
                "REJECTED                               | transfer not reversible | 409 | TRANSFER_NOT_REVERSIBLE | 0",
                // once, for the first request
                "REVERSED, asked with a new request key | transfer not reversible | 409 | TRANSFER_NOT_REVERSIBLE | 1",
                "does not exist                         | transfer not found      | 404 | TRANSFER_NOT_FOUND      | 0",
            ],
        )
        fun reversesOnlyACompletedTransfer(
            transfer: String,
            outcome: String,
            status: Int,
            code: String?,
            reversals: Int,
        ) {
            val id =
                when (transfer) {
                    "COMPLETED" -> annaSendsJohnFifty()
                    "REJECTED" -> rejectedTransfer()
                    "does not exist" -> UUID.randomUUID().toString()
                    else -> annaSendsJohnFifty().also { assertReversed(it) }
                }

            val response = askToReverse(id)

            response.response.status to body(response).path("code").asString(null) shouldBe (status to code)
            reversalsAskedFor() shouldBe List(reversals) { id }
            if (outcome == "transfer not found") {
                lookUp(TestTokens.officerTokenFor(officer), id).response.status shouldBe 404
            } else {
                stateOf(id) shouldBe if (transfer == "REJECTED") "REJECTED" else "REVERSED"
                // A request that is refused before the ledger is asked is not kept (Q5).
                reversalsShownToTheOfficer(id).size shouldBe reversals
            }
        }

        /** The table's row "REQUESTED or PENDING". The ledger answers only after the officer has asked. */
        @Test
        @DisplayName("REQUESTED: transfer not reversible; the officer can ask again once it is COMPLETED")
        fun refusesATransferThatIsStillBeingBooked() {
            val idAtTheLedger = CompletableFuture<String>()
            val officerHasAsked = CountDownLatch(1)
            beforeAHeldAnswer = {
                idAtTheLedger.complete(it)
                officerHasAsked.await(5, TimeUnit.SECONDS)
            }
            val held = ledgerAnswersFirst(booked().withTransformers(HELD_ANSWER))
            val beingSent = CompletableFuture.supplyAsync(::annaSends)
            val id = idAtTheLedger.get(5, TimeUnit.SECONDS)

            try {
                assertNotReversible(id, "REQUESTED")
            } finally {
                officerHasAsked.countDown()
            }

            // 201, or 202 if the 1.5 seconds that Anna waits are over. Then the recovery job finishes it.
            body(beingSent.get(5, TimeUnit.SECONDS)).required("id").asString() shouldBe id
            ledger.removeStub(held)
            waitUntilCompleted(id)
            assertReversed(id)
        }

        /** The table's row "REQUESTED or PENDING", for PENDING. */
        @Test
        @DisplayName("PENDING: transfer not reversible; the officer can ask again once it is COMPLETED")
        fun refusesATransferThatTheLedgerHasNotAnsweredFor() {
            val outage = ledgerAnswersFirst(noAnswer())
            val id = idOf(annaSends(), 202)

            assertNotReversible(id, "PENDING")

            ledger.removeStub(outage)
            waitUntilCompleted(id)
            assertReversed(id)
        }

        @Test
        @DisplayName(
            "Counter-example: The one where T1 was booked but the answer came too late, so T1 is still PENDING. The " +
                "reversal is refused, although the money has moved. The recovery job makes T1 COMPLETED, and then it " +
                "can be reversed",
        )
        fun refusesATransferThatWasBookedButIsStillPending() {
            // Too late for the 1.5 seconds that Anna's request waits (send-transfer.md Q16).
            val late = ledgerAnswersFirst(booked().withFixedDelay(1800))
            val t1 = idOf(annaSends(), 202)

            assertNotReversible(t1, "PENDING")

            ledger.removeStub(late)
            waitUntilCompleted(t1)
            // Anna sent it once, so the recovery job asked again.
            bookingsAskedFor().count { it == t1 } shouldBe 2
            assertReversed(t1)
        }

        private fun askToReverse(id: String) = reverse(TestTokens.officerTokenFor(officer), id)

        private fun assertReversed(id: String) {
            val response = askToReverse(id)
            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            reversalsAskedFor() shouldBe listOf(id)
        }

        /** Nothing changes, and no trace is kept, because the ledger was not asked (Q5). */
        private fun assertNotReversible(
            id: String,
            state: String,
        ) {
            stateOf(id) shouldBe state
            val response = askToReverse(id)
            response.response.status to body(response).path("code").asString(null) shouldBe
                (409 to "TRANSFER_NOT_REVERSIBLE")
            stateOf(id) shouldBe state
            reversalsAskedFor() shouldBe emptyList()
            reversalsShownToTheOfficer(id) shouldBe emptyList()
        }

        private fun rejectedTransfer(): String {
            ledgerAnswersFirst(problem(422, "INSUFFICIENT_FUNDS"))
            val refused = annaSends()
            refused.response.status shouldBe 422
            return body(refused).required("transferId").asString()
        }

        private fun noAnswer() = aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)

        /** Before every other answer to a booking, until it is removed. */
        private fun ledgerAnswersFirst(answer: ResponseDefinitionBuilder): StubMapping =
            ledger.stubFor(post(BOOKINGS).atPriority(1).willReturn(answer))

        private fun idOf(
            sent: MvcTestResult,
            status: Int,
        ): String {
            sent.response.status shouldBe status
            return body(sent).required("id").asString()
        }

        private fun waitUntilCompleted(id: String) = whileTimePasses("completed").until { stateOf(id) == "COMPLETED" }
    }

    @Nested
    @DisplayName("Rule 3: Must give back the amount and the fee, and then show the transfer as REVERSED")
    inner class Rule3 {
        @BeforeEach
        fun ledgerKeepsBalances() = ledgerMovesMoney()

        // In cents: what Anna held and sent; the reversal for Anna, John and FEE; their balances afterwards.
        @ParameterizedTest(name = "{0}: Anna {3}, John {4}, FEE {5}; afterwards Anna {6}, John {7}, FEE {8}; REVERSED")
        @CsvSource(
            delimiter = '|',
            value = [
                "T1                     | 10000 | 5000 | 5050 | -5000 | -50 | 10000 | 0 | 0",
                "T2, sent without a fee |    30 |   30 |   30 |   -30 |   0 |    30 | 0 | 0",
            ],
        )
        fun givesBackTheAmountAndTheFee(
            transfer: String,
            heldMinor: Long,
            amountMinor: Long,
            annaGetsMinor: Long,
            johnGetsMinor: Long,
            feeGetsMinor: Long,
            annasBalanceMinor: Long,
            johnsBalanceMinor: Long,
            feeBalanceMinor: Long,
        ) {
            val accounts = listOf(ledgerHasAccount(anna, heldMinor), ledgerHasAccount(john, 0), FEE_ACCOUNT)
            val sent = send(accounts[0], accounts[1], amountMinor)
            sent.response.status shouldBe 201
            val id = body(sent).required("id").asString()
            val before = accounts.map(balances::of)

            val response = reverse(TestTokens.officerTokenFor(officer), id)

            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            val afterwards = accounts.map(balances::of)
            afterwards.zip(before) { now, then -> now - then } shouldBe
                listOf(annaGetsMinor, johnGetsMinor, feeGetsMinor)
            afterwards shouldBe listOf(annasBalanceMinor, johnsBalanceMinor, feeBalanceMinor)
            stateOf(id) shouldBe "REVERSED"
        }

        @Test
        @DisplayName(
            "Counter-example: The one where Anna sends key K1 of T1 again after the reversal, within 24 hours. She " +
                "gets T1 as REVERSED, marked as a repeat. No new transfer is created; to send the money again she " +
                "uses a new key",
        )
        fun showsAnnaTheReversedTransferWhenSheRepeatsHerRequest() {
            val annasAccount = ledgerHasAccount(anna, 10_000)
            val johnsAccount = ledgerHasAccount(john, 0)
            val k1 = UUID.randomUUID().toString()
            val t1 = body(send(annasAccount, johnsAccount, 5000, k1)).required("id").asString()
            reverse(TestTokens.officerTokenFor(officer), t1).response.status shouldBe 201
            clock.moveForward(Duration.ofHours(23))

            val repeated = send(annasAccount, johnsAccount, 5000, k1)

            repeated.response.status shouldBe 201
            repeated.response.getHeader(REPLAYED) shouldBe "true"
            body(repeated).required("id").asString() shouldBe t1
            body(repeated).required("state").asString() shouldBe "REVERSED"
            bookingsAskedFor() shouldBe listOf(t1)
            balances.of(annasAccount) shouldBe 10_000L
            balances.of(johnsAccount) shouldBe 0L

            val sentAgain = send(annasAccount, johnsAccount, 5000)

            sentAgain.response.status shouldBe 201
            sentAgain.response.getHeader(REPLAYED) shouldBe null
            body(sentAgain).required("state").asString() shouldBe "COMPLETED"
            bookingsAskedFor() shouldBe listOf(t1, body(sentAgain).required("id").asString())
            balances.of(annasAccount) shouldBe 4950L
            balances.of(johnsAccount) shouldBe 5000L
            stateOf(t1) shouldBe "REVERSED"
        }

        @Test
        @DisplayName("A transfer is REVERSED only when the ledger has confirmed the reversal, never before")
        fun showsTheTransferAsReversedOnlyOnceTheLedgerHasConfirmedIt() {
            val t1 = annaSendsJohnFifty()
            val seenByAnna = CompletableFuture<String>()
            // The ledger was asked and has not answered yet.
            beforeAHeldAnswer = { seenByAnna.complete(stateOf(it)) }
            ledger.stubFor(
                post(REVERSALS).atPriority(1).willReturn(booked().withTransformers(HELD_ANSWER)),
            )

            val response = reverse(TestTokens.officerTokenFor(officer), t1)

            seenByAnna.get(5, TimeUnit.SECONDS) shouldBe "COMPLETED"
            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            stateOf(t1) shouldBe "REVERSED"
        }
    }

    @Nested
    @DisplayName("Rule 4: Must leave the transfer COMPLETED when the ledger refuses the reversal")
    inner class Rule4 {
        private lateinit var annasAccount: String
        private lateinit var johnsAccount: String
        private lateinit var t1: String

        @BeforeEach
        fun annaHasSentT1() {
            ledgerMovesMoney()
            annasAccount = ledgerHasAccount(anna, 10_000)
            johnsAccount = ledgerHasAccount(john, 0)
            t1 = body(send(annasAccount, johnsAccount, 5000)).required("id").asString()
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
        }

        // The last three columns are the balances afterwards, in cents: Anna, John, FEE. A closed account is empty.
        @ParameterizedTest(name = "{0}: {1}; T1 is {4}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                "John holds 50.00 EUR        | reversed | 201 | -                  | REVERSED  | 10000 | 0    | 0",
                "John holds 49.99 EUR        | refused  | 422 | INSUFFICIENT_FUNDS | COMPLETED | 4950  | 4999 | 50",
                "Anna has closed her account | refused  | 422 | ACCOUNT_CLOSED     | COMPLETED | 0     | 5000 | 50",
                "John has closed his account | refused  | 422 | ACCOUNT_CLOSED     | COMPLETED | 4950  | 0    | 50",
            ],
        )
        fun leavesTheTransferCompletedWhenTheLedgerRefuses(
            situation: String,
            outcome: String,
            status: Int,
            code: String?,
            state: String,
            annasBalanceMinor: Long,
            johnsBalanceMinor: Long,
            feeBalanceMinor: Long,
        ) {
            when (situation) {
                "John holds 50.00 EUR" -> Unit
                "John holds 49.99 EUR" -> balances.open(johnsAccount, 4999)
                "Anna has closed her account" -> closed(annasAccount)
                "John has closed his account" -> closed(johnsAccount)
                else -> error(situation)
            }
            val before = clock.instant().truncatedTo(ChronoUnit.MICROS)

            val response = reverse(TestTokens.officerTokenFor(officer), t1)

            response.response.status to body(response).path("code").asString(null) shouldBe (status to code)
            stateOf(t1) shouldBe state
            balancesNow() shouldBe listOf(annasBalanceMinor, johnsBalanceMinor, feeBalanceMinor)
            // Kept, with officer, reason, time and why it was refused (Q5).
            val kept = reversalsShownToTheOfficer(t1).single()
            kept.required("state").asString() shouldBe if (outcome == "refused") "REFUSED" else "DONE"
            kept.path("refusalReason").asString(null) shouldBe code
            kept.required("officerId").asString() shouldBe officer
            kept.required("reason").asString() shouldBe REASON
            Instant.parse(kept.required("requestedAt").asString()).shouldBeBetween(before, clock.instant())
        }

        @Test
        @DisplayName(
            "Counter-example: The one where the reversal is refused because John holds 49.99 EUR. He then receives " +
                "10.00 EUR, and the officer asks again with a new key. T1 is reversed, and John keeps 9.99 EUR. A " +
                "refusal is not final",
        )
        fun reversesTheTransferOnceJohnHoldsEnoughAgain() {
            balances.open(johnsAccount, 4999)
            reverse(TestTokens.officerTokenFor(officer), t1).response.status shouldBe 422
            balances.open(johnsAccount, 5999)

            val response = reverse(TestTokens.officerTokenFor(officer), t1)

            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            stateOf(t1) shouldBe "REVERSED"
            balancesNow() shouldBe listOf(10_000L, 999L, 0L)
            // Oldest first (Q10).
            reversalsShownToTheOfficer(t1).map { it.required("state").asString() } shouldBe listOf("REFUSED", "DONE")
        }

        @Test
        @DisplayName(
            """The one where the ledger answers "nothing to reverse" for T1, although T1 is COMPLETED. The two """ +
                """services disagree, which must never happen. T1 stays COMPLETED, the officer is told """ +
                """"transfer not reversible", and the bank's operator is alerted""",
        )
        fun alertsTheOperatorWhenTheLedgerKnowsNoBookingOfACompletedTransfer() {
            ledgerRefusesToReverse("ENTRY_NOT_FOUND")

            val (response, alerts) = withAlerts { reverse(TestTokens.officerTokenFor(officer), t1) }

            response.response.status to body(response).path("code").asString(null) shouldBe
                (409 to "TRANSFER_NOT_REVERSIBLE")
            stateOf(t1) shouldBe "COMPLETED"
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            alerts.filter { t1 in it }.size shouldBe 1
            // The ledger was asked and refused, so this one is kept too, with what the ledger said (Q5).
            val kept = reversalsShownToTheOfficer(t1).single()
            kept.required("state").asString() shouldBe "REFUSED"
            kept.path("refusalReason").asString(null) shouldBe "ENTRY_NOT_FOUND"
        }

        private fun balancesNow() = listOf(annasAccount, johnsAccount, FEE_ACCOUNT).map(balances::of)

        /** The operator is alerted by an ERROR line in the log, as for an unfinished transfer. */
        private fun <T> withAlerts(ask: () -> T): Pair<T, List<String>> {
            val log = LoggerFactory.getLogger("io.github.alexandervoyuev.ledgerpayments.transfers") as Logger
            val lines = ListAppender<ILoggingEvent>().apply { start() }
            log.addAppender(lines)
            try {
                val answer = ask()
                return answer to lines.list.filter { it.level == Level.ERROR }.map { it.formattedMessage }
            } finally {
                log.detachAppender(lines)
            }
        }
    }

    @Nested
    @DisplayName("Rule 5: Must reverse a transfer at most once")
    inner class Rule5 {
        private lateinit var annasAccount: String
        private lateinit var johnsAccount: String

        @BeforeEach
        fun annaAndJohnHaveAccounts() {
            ledgerMovesMoney()
            annasAccount = ledgerHasAccount(anna, 10_000)
            johnsAccount = ledgerHasAccount(john, 0)
        }

        // Before every row, an officer sent key R1 to reverse T1, and T1 was REVERSED. Then Anna sent John 50.00 EUR
        // again, as T3: Anna 49.50, John 50.00, FEE 0.50. A request without a good key is for T3, because a reversal of
        // T1 would be refused anyway. The last three columns are the balances after the row, in cents: Anna, John, FEE.
        @ParameterizedTest(name = "{0}, key {1}, {2}, {3} reason, {4} later: {5}")
        @CsvSource(
            delimiter = '|',
            value = [
                // a retry after a lost answer
                "the same officer | R1        | T1 | the same | PT0S  | REVERSED, a repeat        | 4950  | 5000 | 50",
                // another transfer or another reason
                "the same officer | R1        | T3 | the same | PT0S  | refused: key already used | 4950  | 5000 | 50",
                "the same officer | R1        | T1 | another  | PT0S  | refused: key already used | 4950  | 5000 | 50",
                // no key, or a blank key
                "the same officer | none      | T3 | the same | PT0S  | refused: no key           | 4950  | 5000 | 50",
                "the same officer | empty     | T3 | the same | PT0S  | refused: no key           | 4950  | 5000 | 50",
                "the same officer | spaces    | T3 | the same | PT0S  | refused: no key           | 4950  | 5000 | 50",
                // the key is forgotten, but T1 is REVERSED
                "the same officer | R1        | T1 | the same | PT24H | refused: not reversible   | 4950  | 5000 | 50",
                // the longest key allowed, and one character more
                "the same officer | 255 chars | T3 | the same | PT0S  | reversed                  | 10000 | 0    | 0",
                "the same officer | 256 chars | T3 | the same | PT0S  | refused: no key           | 4950  | 5000 | 50",
                // keys are kept per officer
                "another officer  | R1        | T3 | the same | PT0S  | reversed                  | 10000 | 0    | 0",
            ],
        )
        fun reversesAtMostOncePerKeyAndOfficer(
            whoAsks: String,
            key: String,
            transfer: String,
            reason: String,
            later: Duration,
            outcome: String,
            annasBalanceMinor: Long,
            johnsBalanceMinor: Long,
            feeBalanceMinor: Long,
        ) {
            val t1 = annaSendsFifty()
            val r1 = UUID.randomUUID().toString()
            val first = reverse(TestTokens.officerTokenFor(officer), t1, key = r1)
            first.response.status to body(first).path("state").asString(null) shouldBe (201 to "REVERSED")
            first.response.getHeader(REPLAYED) shouldBe null
            val t3 = annaSendsFifty()
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            clock.moveForward(later)
            val asking = if (whoAsks == "another officer") UUID.randomUUID().toString() else officer

            val next =
                reverse(
                    TestTokens.officerTokenFor(asking),
                    if (transfer == "T1") t1 else t3,
                    reason = if (reason == "another") "The customer asked for it" else REASON,
                    key = keyOf(key, r1),
                )

            when (outcome) {
                "REVERSED, a repeat" -> assertRepeated(next, first)
                "reversed" -> assertReversed(next)
                "refused: key already used" -> assertRefused(next, 422, "IDEMPOTENCY_KEY_REUSED")
                "refused: no key" -> assertRefused(next, 400, "VALIDATION_FAILED")
                "refused: not reversible" -> assertRefused(next, 409, "TRANSFER_NOT_REVERSIBLE")
                else -> error(outcome)
            }
            val t3IsReversed = outcome == "reversed"
            reversalsAskedFor() shouldBe if (t3IsReversed) listOf(t1, t3) else listOf(t1)
            balancesNow() shouldBe listOf(annasBalanceMinor, johnsBalanceMinor, feeBalanceMinor)
            stateOf(t1) shouldBe "REVERSED"
            stateOf(t3) shouldBe if (t3IsReversed) "REVERSED" else "COMPLETED"
            reversalsShownToTheOfficer(t1).size shouldBe 1
            reversalsShownToTheOfficer(t3).size shouldBe if (t3IsReversed) 1 else 0
        }

        @Test
        @DisplayName(
            """The one where two officers ask to reverse T1 at the same moment. It is booked once: Anna +50.50, """ +
                """John −50.00, FEE −0.50. One of them gets T1 as REVERSED, the other is refused as """ +
                """"transfer not reversible"""",
        )
        fun reversesOnceWhenTwoOfficersAskAtTheSameMoment() {
            val t1 = annaSendsFifty()
            // The second officer asks while the ledger is still reversing T1 for the first one.
            ledgerReversesSlowly()
            val sameMoment = CyclicBarrier(2)
            val ask = {
                val token = TestTokens.officerTokenFor(UUID.randomUUID().toString())
                sameMoment.await(5, TimeUnit.SECONDS)
                reverse(token, t1)
            }

            val answers = List(2) { CompletableFuture.supplyAsync(ask) }.map { it.get(10, TimeUnit.SECONDS) }

            val (reversed, refused) = answers.sortedBy { it.response.status }
            assertReversed(reversed)
            assertRefused(refused, 409, "TRANSFER_NOT_REVERSIBLE")
            reversalsAskedFor() shouldBe listOf(t1)
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
            stateOf(t1) shouldBe "REVERSED"
        }

        @Test
        @DisplayName(
            "The one where an officer's request to reverse T1 arrives 20 times at the same moment, always with key " +
                "R1. T1 is booked back once, and all 20 get T1 as REVERSED, 19 of them marked as a repeat (Q11)",
        )
        fun reversesOnceWhenTheSameRequestArrivesTwentyTimesAtTheSameMoment() {
            val t1 = annaSendsFifty()
            // The repeats arrive while the ledger is still reversing T1 for the first request.
            ledgerReversesSlowly()
            val token = TestTokens.officerTokenFor(officer)
            val r1 = UUID.randomUUID().toString()
            val sameMoment = CyclicBarrier(20)
            val ask =
                Callable {
                    sameMoment.await(5, TimeUnit.SECONDS)
                    reverse(token, t1, key = r1)
                }

            val answers =
                Executors.newVirtualThreadPerTaskExecutor().use { clients ->
                    clients.invokeAll(List(20) { ask }).map { it.get(30, TimeUnit.SECONDS) }
                }

            answers.map { it.response.status to body(it).path("state").asString(null) } shouldBe
                List(20) { 201 to "REVERSED" }
            answers.count { it.response.getHeader(REPLAYED) == null } shouldBe 1
            answers.count { it.response.getHeader(REPLAYED) == "true" } shouldBe 19
            reversalsAskedFor() shouldBe listOf(t1)
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
            reversalsShownToTheOfficer(t1).size shouldBe 1
        }

        @Test
        @DisplayName(
            "Counter-example: The one where Anna sent John 50.00 EUR twice, as T1 and T3. Reversing T1 leaves T3 " +
                "COMPLETED, and T3 can be reversed on its own",
        )
        fun reversesEachOfTwoEqualTransfersOnItsOwn() {
            // 100.00 EUR would not cover both with their fees.
            balances.open(annasAccount, 20_000)
            val t1 = annaSendsFifty()
            val t3 = annaSendsFifty()
            balancesNow() shouldBe listOf(9900L, 10_000L, 100L)

            assertReversed(reverse(TestTokens.officerTokenFor(officer), t1))

            listOf(t1, t3).map(::stateOf) shouldBe listOf("REVERSED", "COMPLETED")
            balancesNow() shouldBe listOf(14_950L, 5000L, 50L)

            assertReversed(reverse(TestTokens.officerTokenFor(officer), t3))

            listOf(t1, t3).map(::stateOf) shouldBe listOf("REVERSED", "REVERSED")
            balancesNow() shouldBe listOf(20_000L, 0L, 0L)
            reversalsAskedFor() shouldBe listOf(t1, t3)
        }

        /** Decided in Rule 4, but it needs the key of this rule. */
        @Test
        @DisplayName(
            "The one where a reversal that the ledger refused uses up its request key, so a retry after a lost " +
                "answer sees the same outcome (Q5)",
        )
        fun usesUpTheKeyOfARefusedReversal() {
            val t1 = annaSendsFifty()
            balances.open(johnsAccount, 4999)
            val r1 = UUID.randomUUID().toString()
            val first = reverse(TestTokens.officerTokenFor(officer), t1, key = r1)
            assertRefused(first, 422, "INSUFFICIENT_FUNDS")
            // John receives 10.00 EUR, so the ledger would reverse it now.
            balances.open(johnsAccount, 5999)

            val repeat = reverse(TestTokens.officerTokenFor(officer), t1, key = r1)

            repeat.response.status to body(repeat).path("code").asString(null) shouldBe (422 to "INSUFFICIENT_FUNDS")
            repeat.response.getHeader(REPLAYED) shouldBe "true"
            body(repeat) shouldBe body(first)
            reversalsAskedFor() shouldBe listOf(t1)
            balancesNow() shouldBe listOf(4950L, 5999L, 50L)
            stateOf(t1) shouldBe "COMPLETED"
            reversalsShownToTheOfficer(t1).size shouldBe 1
        }

        /** Decided in Rule 4, but it needs the key of this rule. */
        @Test
        @DisplayName(
            "The one where a request that is refused before the ledger is asked does not use up its key (Q5)",
        )
        fun doesNotUseUpTheKeyOfARequestThatTheLedgerNeverSaw() {
            val t1 = annaSendsFifty()
            // She holds 49.50 EUR now, which does not cover 50.00 EUR and the fee.
            val rejected = body(send(annasAccount, johnsAccount, 5000)).required("transferId").asString()
            val r1 = UUID.randomUUID().toString()
            val refused = reverse(TestTokens.officerTokenFor(officer), rejected, key = r1)
            assertRefused(refused, 409, "TRANSFER_NOT_REVERSIBLE")

            val response = reverse(TestTokens.officerTokenFor(officer), t1, key = r1)

            assertReversed(response)
            reversalsAskedFor() shouldBe listOf(t1)
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
        }

        private fun balancesNow() = listOf(annasAccount, johnsAccount, FEE_ACCOUNT).map(balances::of)

        private fun annaSendsFifty(): String {
            val sent = send(annasAccount, johnsAccount, 5000)
            sent.response.status to body(sent).path("state").asString(null) shouldBe (201 to "COMPLETED")
            return body(sent).required("id").asString()
        }

        private fun ledgerReversesSlowly() {
            ledger.stubFor(
                post(REVERSALS)
                    .atPriority(1)
                    .willReturn(booked().withTransformers(LedgerBalances.NAME).withFixedDelay(300)),
            )
        }

        /** Null when the request has no key. */
        private fun keyOf(
            name: String,
            r1: String,
        ): String? =
            when (name) {
                "R1" -> r1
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
            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            response.response.getHeader(REPLAYED) shouldBe "true"
            response.response.getHeader(HttpHeaders.LOCATION) shouldBe first.response.getHeader(HttpHeaders.LOCATION)
            body(response) shouldBe body(first)
        }

        private fun assertReversed(response: MvcTestResult) {
            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            response.response.getHeader(REPLAYED) shouldBe null
        }

        private fun assertRefused(
            response: MvcTestResult,
            status: Int,
            code: String,
        ) {
            response.response.status to body(response).path("code").asString(null) shouldBe (status to code)
            response.response.getHeader(REPLAYED) shouldBe null
        }
    }

    @Nested
    @DisplayName("Rule 6: Must not treat a late answer from the ledger as a failure")
    inner class Rule6 {
        private lateinit var annasAccount: String
        private lateinit var johnsAccount: String
        private lateinit var t1: String

        @BeforeEach
        fun annaHasSentT1() {
            ledgerMovesMoney()
            annasAccount = ledgerHasAccount(anna, 10_000)
            johnsAccount = ledgerHasAccount(john, 0)
            t1 = body(send(annasAccount, johnsAccount, 5000)).required("id").asString()
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
        }

        // The first answer to the officer is always "not known yet". The last three columns are the balances at the
        // end, in cents: Anna, John, FEE. Where the ledger refuses, John has closed his account, which is empty then.
        @ParameterizedTest(name = "{0}, {1}; the ledger then {2}: T1 is {3} at the end")
        @CsvSource(
            delimiter = '|',
            value = [
                // the recovery job asks again; the ledger returns the reversal it already made
                "booked     | answer too late    | confirms | REVERSED  | 10000 | 0 | 0",
                // the recovery job asks again once the ledger is back
                "not booked | the ledger is down | confirms | REVERSED  | 10000 | 0 | 0",
                "not booked | the ledger is down | refuses  | COMPLETED | 4950  | 0 | 50",
            ],
        )
        fun finishesAReversalWhoseAnswerDidNotCome(
            reversal: String,
            answer: String,
            then: String,
            finalState: String,
            annasBalanceMinor: Long,
            johnsBalanceMinor: Long,
            feeBalanceMinor: Long,
        ) {
            val outage = if (answer == "answer too late") ledgerReversesTooLate() else ledgerIsDown()

            assertNotKnownYet(reverse(TestTokens.officerTokenFor(officer), t1))
            balancesNow() shouldBe if (reversal == "booked") listOf(10_000L, 0L, 0L) else listOf(4950L, 5000L, 50L)

            if (then == "refuses") closed(johnsAccount)
            ledger.removeStub(outage)
            recoveryJobFinishesTheReversal()

            stateOf(t1) shouldBe finalState
            reversalsAskedFor().toSet() shouldBe setOf(t1)
            balancesNow() shouldBe listOf(annasBalanceMinor, johnsBalanceMinor, feeBalanceMinor)
            assertKeptAs(if (then == "refuses") "REFUSED" to "ACCOUNT_CLOSED" else "DONE" to null)
        }

        @Test
        @DisplayName(
            "The one where the ledger is down when the officer asks, and John spends his 50.00 EUR as soon as it is " +
                """back. The recovery job is refused as "insufficient funds". T1 stays COMPLETED, and the officer """ +
                "can see that the reversal was refused",
        )
        fun leavesTheTransferCompletedWhenJohnHasSpentTheMoney() {
            val marysAccount = ledgerHasAccount(owner = UUID.randomUUID().toString(), balanceMinor = 0)
            val outage = ledgerIsDown()
            assertNotKnownYet(reverse(TestTokens.officerTokenFor(officer), t1))

            // The ledger is back for John first. With the fee, he spends all of his 50.00 EUR.
            val spent = send(johnsAccount, marysAccount, 4950, sender = john)
            spent.response.status to body(spent).path("state").asString(null) shouldBe (201 to "COMPLETED")
            balancesNow() shouldBe listOf(4950L, 0L, 100L)
            ledger.removeStub(outage)
            recoveryJobFinishesTheReversal()

            stateOf(t1) shouldBe "COMPLETED"
            assertKeptAs("REFUSED" to "INSUFFICIENT_FUNDS")
            balancesNow() shouldBe listOf(4950L, 0L, 100L)
            balances.of(marysAccount) shouldBe 4950L
        }

        @Test
        @DisplayName(
            "The one where another request to reverse T1, with a new key, arrives while the first is not finished. " +
                """It is refused as "transfer not reversible", because a reversal is already under way""",
        )
        fun refusesAnotherRequestWhileAReversalIsUnderWay() {
            val outage = ledgerIsDown()
            assertNotKnownYet(reverse(TestTokens.officerTokenFor(officer), t1))

            val another = reverse(TestTokens.officerTokenFor(officer), t1)

            another.response.status to body(another).path("code").asString(null) shouldBe
                (409 to "TRANSFER_NOT_REVERSIBLE")
            stateOf(t1) shouldBe "COMPLETED"
            assertKeptAs("PENDING" to null)
            ledger.removeStub(outage)
            recoveryJobFinishesTheReversal()
            stateOf(t1) shouldBe "REVERSED"
            assertKeptAs("DONE" to null)
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
        }

        @Test
        @DisplayName(
            "Counter-example: The one where the officer signs out before the reversal is finished. It is finished " +
                "all the same (`reverse-journal-entry.md` Rule 7)",
        )
        fun finishesTheReversalAfterTheOfficerHasSignedOut() {
            val outage = ledgerIsDown()
            assertNotKnownYet(reverse(TestTokens.officerTokenFor(officer), t1))
            ledger.removeStub(outage)

            // The officer has signed out and sends nothing more. Only Anna looks.
            whileTimePasses("Anna sees T1 as REVERSED").until { stateOf(t1) == "REVERSED" }

            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
            ledger
                .findAll(postRequestedFor(urlEqualTo(REVERSALS)))
                .map { it.getHeader(HttpHeaders.AUTHORIZATION) }
                .toSet() shouldBe setOf(AS_THE_SERVICE)
        }

        private fun balancesNow() = listOf(annasAccount, johnsAccount, FEE_ACCOUNT).map(balances::of)

        /** T1 stays COMPLETED, and the officer sees that its reversal is pending (Q6). */
        private fun assertNotKnownYet(response: MvcTestResult) {
            response.response.status to body(response).path("state").asString(null) shouldBe (202 to "COMPLETED")
            stateOf(t1) shouldBe "COMPLETED"
            assertKeptAs("PENDING" to null)
            // A late answer may still be on its way, and must not be taken for a question of the recovery job.
            await().atMost(FINISHED).until { t1 in reversalsAskedFor() }
        }

        /** The state of the only reversal of T1, and why it was refused. */
        private fun assertKeptAs(expected: Pair<String, String?>) {
            val kept = reversalsShownToTheOfficer(t1).single()
            kept.required("state").asString() to kept.path("refusalReason").asString(null) shouldBe expected
        }

        /** First the ledger must be asked again, which only the recovery job does. The officer's request asked once. */
        private fun recoveryJobFinishesTheReversal() {
            whileTimePasses("the recovery job asks the ledger again").until { reversalsAskedFor().size > 1 }
            whileTimePasses("the recovery job finishes the reversal").until {
                reversalsShownToTheOfficer(t1).none { it.required("state").asString() == "PENDING" }
            }
        }

        /** It reverses at once, but answers after the 1.5 seconds that the officer's request waits. */
        private fun ledgerReversesTooLate(): StubMapping =
            ledgerAnswersReversals(
                booked().withTransformers(LedgerBalances.NAME).withFixedDelay(1800),
            )

        /** Only reversals fail, because the officer's request asks the ledger nothing else. */
        private fun ledgerIsDown(): StubMapping =
            ledgerAnswersReversals(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))

        /** Before every other answer to a reversal, until it is removed. */
        private fun ledgerAnswersReversals(answer: ResponseDefinitionBuilder): StubMapping =
            ledger.stubFor(post(REVERSALS).atPriority(1).willReturn(answer))
    }

    @Nested
    @DisplayName("Rule 7: Must keep who asked for a reversal, when and why")
    inner class Rule7 {
        private lateinit var annasAccount: String
        private lateinit var johnsAccount: String
        private lateinit var t1: String

        @BeforeEach
        fun annaHasSentT1() {
            ledgerMovesMoney()
            annasAccount = ledgerHasAccount(anna, 10_000)
            johnsAccount = ledgerHasAccount(john, 0)
            t1 = body(send(annasAccount, johnsAccount, 5000)).required("id").asString()
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
        }

        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            delimiter = '|',
            value = [
                "Sent twice by mistake, customer called | reversed",
                // the longest reason allowed, and one character more
                "500 characters                         | reversed",
                "501 characters                         | refused",
                // none, or blank
                "none                                   | refused",
                "empty                                  | refused",
                "spaces                                 | refused",
                "a NUL character                        | refused",
            ],
        )
        fun keepsWhoAskedWhenAndWhy(
            given: String,
            outcome: String,
        ) {
            val reason = reasonOf(given)
            val r1 = UUID.randomUUID().toString()
            val before = clock.instant().truncatedTo(ChronoUnit.MICROS)

            val response = reverse(TestTokens.officerTokenFor(officer), t1, reason, key = r1)

            if (outcome == "reversed") {
                assertReversed(response)
                assertKept(reason, before)
            } else {
                response.response.status to body(response).path("code").asString(null) shouldBe
                    (400 to "VALIDATION_FAILED")
                reversalsAskedFor() shouldBe emptyList()
                balancesNow() shouldBe listOf(4950L, 5000L, 50L)
                stateOf(t1) shouldBe "COMPLETED"
                reversalsShownToTheOfficer(t1) shouldBe emptyList()
                // The key is not used up.
                assertReversed(reverse(TestTokens.officerTokenFor(officer), t1, REASON, key = r1))
                assertKept(REASON, before)
            }
        }

        @Test
        @DisplayName(
            "The one where Anna looks up T1 after the reversal. She sees it REVERSED, with the amount and the fee as " +
                "they were sent, and when it was reversed (Q8)",
        )
        fun showsAnnaThatAndWhenHerTransferWasReversed() {
            val sent = body(lookUp(TestTokens.tokenFor(anna), t1)) as ObjectNode
            sent.required("amountMinor").longValue() shouldBe 5000L
            sent.required("feeMinor").longValue() shouldBe 50L
            assertReversed(reverse(TestTokens.officerTokenFor(officer), t1))

            val seen = body(lookUp(TestTokens.tokenFor(anna), t1)) as ObjectNode

            // When the ledger booked it (Q13).
            seen.required("reversedAt").asString() shouldBe BOOKED_AT
            // Nothing else is new, so neither the reason nor the officer (Q8).
            seen.apply { remove("reversedAt") } shouldBe sent.put("state", "REVERSED")
        }

        /**
         * The posting history belongs to the ledger. Its `ReverseJournalEntryIT` tests John's posting (Rule 1), and how
         * a history shows a reversal, with Anna's (Rule 2).
         */
        @Test
        @DisplayName(
            """Counter-example: The one where John looks up T1 after the reversal. It is still "transfer not """ +
                """found" (`send-transfer.md` Rule 7). He sees −50.00 EUR in his posting history, with the """ +
                """kind "reversal" and the id of T1""",
        )
        fun stillShowsJohnNoTransfer() {
            assertReversed(reverse(TestTokens.officerTokenFor(officer), t1))

            val response = lookUp(TestTokens.tokenFor(john), t1)

            response.response.status to body(response).path("code").asString(null) shouldBe
                (404 to "TRANSFER_NOT_FOUND")
            // The ledger was told the id of T1, and took 50.00 EUR from John.
            reversalsAskedFor() shouldBe listOf(t1)
            balances.of(johnsAccount) shouldBe 0L
        }

        @Test
        @DisplayName("The officer is taken from the verified identity, never from the request")
        fun ignoresAnOfficerNamedInTheRequest() {
            val before = clock.instant().truncatedTo(ChronoUnit.MICROS)
            val someoneElse = UUID.randomUUID().toString()

            val response =
                askForReversal(
                    TestTokens.officerTokenFor(officer),
                    t1,
                    UUID.randomUUID().toString(),
                    mapOf("reason" to REASON, "officerId" to someoneElse, "officer" to someoneElse),
                )

            assertReversed(response)
            assertKept(REASON, before)
        }

        private fun balancesNow() = listOf(annasAccount, johnsAccount, FEE_ACCOUNT).map(balances::of)

        /** Null when the request gives none. */
        private fun reasonOf(given: String): String? =
            when (given) {
                "500 characters" -> "r".repeat(500)
                "501 characters" -> "r".repeat(501)
                "none" -> null
                "empty" -> ""
                "spaces" -> "   "
                "a NUL character" -> "Sent\u0000 twice"
                else -> given
            }

        private fun assertReversed(response: MvcTestResult) {
            response.response.status to body(response).path("state").asString(null) shouldBe (201 to "REVERSED")
            response.response.getHeader(REPLAYED) shouldBe null
            reversalsAskedFor() shouldBe listOf(t1)
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
        }

        private fun assertKept(
            reason: String?,
            askedAfter: Instant,
        ) {
            val kept = reversalsShownToTheOfficer(t1).single()
            kept.required("state").asString() shouldBe "DONE"
            kept.required("officerId").asString() shouldBe officer
            kept.required("reason").asString() shouldBe reason
            Instant.parse(kept.required("requestedAt").asString()).shouldBeBetween(askedAfter, clock.instant())
        }
    }

    /** Only an empty account can be closed (`close-account.md` Rule 1). */
    private fun closed(account: String) {
        balances.open(account, 0)
        ledgerRefusesToReverse("ACCOUNT_CLOSED")
    }

    private fun ledgerRefusesToReverse(code: String) {
        ledger.stubFor(post(REVERSALS).atPriority(1).willReturn(problem(422, code)))
    }

    /** The ledger's answer to a booking, and to a reversal. */
    private fun booked() =
        okJson("""{"id": "${UUID.randomUUID()}", "bookedAt": "$BOOKED_AT", "postings": []}""").withStatus(201)

    /** A minute passes at every look, because the pauses of the recovery job grow (send-transfer.md Q10). */
    private fun whileTimePasses(until: String) =
        await(until)
            .atMost(FINISHED)
            .pollInterval(Duration.ofMillis(100))
            .conditionEvaluationListener { clock.moveForward(Duration.ofMinutes(1)) }

    /** The stand-in books and reverses as the balances decide, from now on. */
    private fun ledgerMovesMoney() {
        balances.open(FEE_ACCOUNT, 0)
        listOf(BOOKINGS, REVERSALS).forEach {
            ledger.stubFor(
                post(it)
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                    .willReturn(booked().withTransformers(LedgerBalances.NAME)),
            )
        }
    }

    /** T1 of the spec: COMPLETED, with the fee of 0.50 EUR. Returns its id. */
    private fun annaSendsJohnFifty(): String {
        val sent = annaSends()
        sent.response.status shouldBe 201
        body(sent).required("state").asString() shouldBe "COMPLETED"
        body(sent).required("feeMinor").longValue() shouldBe 50L
        return body(sent).required("id").asString()
    }

    /** 50.00 EUR to John, whatever the ledger answers. */
    private fun annaSends(): MvcTestResult =
        send(
            fromAccount = ledgerHasAccount(owner = anna, balanceMinor = 10_000),
            toAccount = ledgerHasAccount(owner = john, balanceMinor = 0),
            amountMinor = 5000,
        )

    private fun send(
        fromAccount: String,
        toAccount: String,
        amountMinor: Long,
        key: String = UUID.randomUUID().toString(),
        sender: String = anna,
    ): MvcTestResult =
        mvc
            .post()
            .uri("/api/v1/transfers")
            .headers {
                it.setBearerAuth(TestTokens.tokenFor(sender))
                it[IDEMPOTENCY_KEY] = key
            }.contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {"fromAccountId": "$fromAccount", "toAccountId": "$toAccount", "amountMinor": $amountMinor,
                 "currency": "EUR"}
                """,
            ).exchange()

    /** What Anna sees. */
    private fun stateOf(id: String) = body(lookUp(TestTokens.tokenFor(anna), id)).required("state").asString()

    private fun reversalsShownToTheOfficer(id: String): List<JsonNode> =
        body(lookUp(TestTokens.officerTokenFor(officer), id)).required("reversals").values().toList()

    /** Sends no token if it is null, no reason and no key either. */
    private fun reverse(
        token: String?,
        id: String,
        reason: String? = REASON,
        key: String? = UUID.randomUUID().toString(),
    ): MvcTestResult = askForReversal(token, id, key, if (reason == null) emptyMap() else mapOf("reason" to reason))

    private fun askForReversal(
        token: String?,
        id: String,
        key: String?,
        content: Map<String, String>,
    ): MvcTestResult =
        mvc
            .post()
            .uri("/api/v1/transfers/$id/reversal")
            .headers { headers ->
                token?.let(headers::setBearerAuth)
                key?.let { headers[IDEMPOTENCY_KEY] = it }
            }.contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(content))
            .exchange()

    private fun lookUp(
        token: String,
        id: String,
    ): MvcTestResult =
        mvc
            .get()
            .uri("/api/v1/transfers/$id")
            .headers { it.setBearerAuth(token) }
            .exchange()

    /** An empty answer reads as a body without fields. */
    private fun body(response: MvcTestResult): JsonNode =
        response.response.contentAsByteArray.let { if (it.isEmpty()) json.createObjectNode() else json.readTree(it) }

    private fun ledgerHasAccount(
        owner: String,
        balanceMinor: Long,
    ): String {
        val id = UUID.randomUUID().toString()
        balances.open(id, balanceMinor)
        ledger.stubFor(
            get("/internal/customer-accounts/$id")
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                .willReturn(
                    okJson(
                        """
                        {"id": "$id", "ownerId": "$owner", "currency": "EUR", "status": "OPEN",
                         "availableBalanceMinor": $balanceMinor}
                        """,
                    ),
                ),
        )
        return id
    }

    private fun bookingsAskedFor() = transfersNamedAt(BOOKINGS)

    private fun reversalsAskedFor() = transfersNamedAt(REVERSALS)

    /** The ledger is told the transfer's id as the `Idempotency-Key`, for a booking and for its reversal. */
    private fun transfersNamedAt(command: String): List<String> =
        ledger.findAll(postRequestedFor(urlEqualTo(command))).map { it.getHeader(IDEMPOTENCY_KEY) }

    companion object {
        private const val IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val REPLAYED = "Idempotent-Replayed"
        private const val BOOKINGS = "/internal/bookings"
        private const val REVERSALS = "/internal/reversals"
        private const val REASON = "Sent twice by mistake, customer called"
        private const val HELD_ANSWER = "held-answer"
        private const val BOOKED_AT = "2026-12-30T09:00:00.123456Z"
        private const val SERVICE_SIGN_IN = "/realms/ledger-payments/protocol/openid-connect/token"
        private const val SERVICE_TOKEN = "transfers-service-token"

        /** The service reverses as itself, never with the officer's token (`reverse-journal-entry.md` Q10). */
        private const val AS_THE_SERVICE = "Bearer $SERVICE_TOKEN"

        /** How long a test waits for a transfer to be finished, in real time. */
        private val FINISHED = Duration.ofSeconds(5)

        /** The same in every test, because the service asks for it only once. */
        private val FEE_ACCOUNT = UUID.randomUUID().toString()

        /** Runs before a stub with the transformer [HELD_ANSWER] answers, with the transfer's id. */
        @Volatile
        private var beforeAHeldAnswer: (transfer: String) -> Unit = {}

        private val heldAnswer =
            object : ResponseDefinitionTransformerV2 {
                override fun getName() = HELD_ANSWER

                override fun applyGlobally() = false

                override fun transform(serveEvent: ServeEvent): ResponseDefinition {
                    beforeAHeldAnswer(serveEvent.request.getHeader(IDEMPOTENCY_KEY))
                    return serveEvent.responseDefinition
                }
            }

        private val balances = LedgerBalances()

        private val ledger =
            WireMockServer(options().bindAddress("127.0.0.1").dynamicPort().extensions(heldAnswer, balances))
                .apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun addresses(registry: DynamicPropertyRegistry) {
            registry.add("ledger-service.url") { ledger.baseUrl() }
            registry.add("spring.security.oauth2.client.provider.keycloak.token-uri") { ledger.url(SERVICE_SIGN_IN) }
        }
    }
}
