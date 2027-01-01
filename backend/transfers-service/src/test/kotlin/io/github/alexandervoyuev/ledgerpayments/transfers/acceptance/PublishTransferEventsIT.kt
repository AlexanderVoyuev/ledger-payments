package io.github.alexandervoyuev.ledgerpayments.transfers.acceptance

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.containing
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
import com.networknt.schema.Error
import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SchemaRegistryConfig
import com.networknt.schema.SpecificationVersion
import com.zaxxer.hikari.HikariDataSource
import io.github.alexandervoyuev.ledgerpayments.transfers.KafkaTestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.TestClock
import io.github.alexandervoyuev.ledgerpayments.transfers.TestTokens
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.TransfersServiceApplication
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.AlterConfigOp
import org.apache.kafka.clients.admin.ConfigEntry
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.errors.RecordTooLargeException
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.assertj.MockMvcTester
import org.springframework.test.web.servlet.assertj.MvcTestResult
import org.testcontainers.containers.GenericContainer
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Acceptance tests for `docs/specs/publish-transfer-events.md`. They read `transfers.events` from Kafka as a downstream
 * service would. WireMock stands in for `ledger-service` and Keycloak.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(
    TestcontainersConfiguration::class,
    KafkaTestcontainersConfiguration::class,
    TestTokens::class,
    TestClock::class,
)
class PublishTransferEventsIT(
    @Autowired private val mvc: MockMvcTester,
    @Autowired private val json: JsonMapper,
    @Autowired private val clock: TestClock.MovableClock,
    @Autowired private val kafka: KafkaContainer,
    @Autowired private val postgres: PostgreSQLContainer,
    @Autowired private val dataSource: DataSource,
) {
    private val anna = UUID.randomUUID().toString()
    private val john = UUID.randomUUID().toString()
    private val officer = UUID.randomUUID().toString()
    private val annasAccount = UUID.randomUUID().toString()
    private val johnsAccount = UUID.randomUUID().toString()

    /** Anna held 100.00 EUR, John 0.00 EUR and the FEE account 0.00 EUR, and the ledger moves the money. */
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
        mapOf(BOOKINGS to BOOKED_AT, REVERSALS to REVERSED_AT).forEach { (command, bookedAt) ->
            ledger.stubFor(
                post(command)
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                    .willReturn(moneyMoves(bookedAt)),
            )
        }
        balances.open(FEE_ACCOUNT, 0)
        ledgerHasAccount(annasAccount, owner = anna, balanceMinor = 10_000)
        ledgerHasAccount(johnsAccount, owner = john, balanceMinor = 0)
    }

    @Nested
    @DisplayName("Rule 1: Must publish how every transfer ended, and nothing that is not decided yet")
    inner class Rule1 {
        // Balances are in minor units. Every row compares all events about Anna's account, so an event too many fails
        // as a missing one does. "None yet" of the PENDING transfer is checked before the recovery job may finish it.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            delimiter = '|',
            value = [
                // what happens to the transfer                         | its events         | Anna  | John | FEE
                "T1 is booked                                           | completed          | 4950  | 5000 | 50",
                "the ledger refuses it as \"insufficient funds\"        | rejected           | 5049  | 0    | 0",
                // one more; the first one stays as it is
                "T1 is reversed                                         | completed reversed | 10000 | 0    | 0",
                "the ledger's answer comes too late                     | completed          | 4950  | 5000 | 50",
                // no new one; the event of T1 exists already
                "Anna sends T1 again with the same request key          | completed          | 4950  | 5000 | 50",
                "the request is refused before there is a transfer      | none               | 10000 | 0    | 0",
                // John has sent 10.00 EUR on, with a fee of his own
                "the ledger refuses to reverse T1, so T1 stays COMPLETED | completed         | 4950  | 3950 | 100",
            ],
        )
        fun publishesHowEveryTransferEnded(
            whatHappens: String,
            published: String,
            annasMinor: Long,
            johnsMinor: Long,
            feeMinor: Long,
        ) {
            val transfer =
                when (whatHappens) {
                    "T1 is booked" -> annaSendsT1()
                    "the ledger refuses it as \"insufficient funds\"" -> annaSendsMoreThanSheHas()
                    "T1 is reversed" -> annaSendsT1().also(::officerReverses)
                    "the ledger's answer comes too late" -> annaSendsT1AndTheAnswerComesTooLate()
                    "Anna sends T1 again with the same request key" -> annaSendsT1Twice()
                    "the request is refused before there is a transfer" -> null.also { annaIsRefusedAtTheDoor() }
                    "the ledger refuses to reverse T1, so T1 stays COMPLETED" -> annaSendsT1().also(::cannotBeReversed)
                    else -> error(whatHappens)
                }

            balancesNow() shouldBe listOf(annasMinor, johnsMinor, feeMinor)
            assertPublished(
                when (published) {
                    "none" -> emptyList()
                    else -> published.split(" ").map { Event(transfer.shouldNotBeNull(), typeOf(it)) }
                },
            )
        }

        // To the database, a service that stops is a lost connection. The test holds the row of T1 when the ledger
        // answers, so the service waits to store the answer, and then the test cuts its connection. That is the "T1 is
        // not finished" half of the example. The other half is the next test.
        @Test
        @DisplayName(
            "The one where `transfers-service` stops while it stores the ledger's answer for T1. Either T1 is " +
                "COMPLETED and its event is published after the restart, or T1 is not finished and nothing is " +
                "published. The recovery job then finishes T1, and its event follows. There is never one without the " +
                "other.",
        )
        fun publishesNothingWhenItStopsBeforeTheAnswerIsStored() {
            val stopped = stopWhileTheAnswerIsStored(::annaSendsFifty)

            // No answer at all: the request ended with the lost connection.
            stopped.unresolvedException.shouldNotBeNull()
            val t1 = bookingsAskedFor().single()
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            assertPublished(emptyList())
            stateOf(t1) shouldBe "REQUESTED"

            whileTimePasses("the recovery job finishes T1").until { stateOf(t1) == "COMPLETED" }

            assertPublished(listOf(Event(t1, COMPLETED)))
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
        }

        // The other half. A second copy of the service, in its own process, completes T1 while Kafka does not answer,
        // so nobody can publish the event, and is killed. Afterwards the event must come from a copy that never saw the
        // request, as after a restart: here it is the one that this test runs in.
        @Test
        @DisplayName(
            "The one where `transfers-service` stops while it stores the ledger's answer for T1. Either T1 is " +
                "COMPLETED and its event is published after the restart, or T1 is not finished and nothing is " +
                "published. The recovery job then finishes T1, and its event follows. There is never one without the " +
                "other. (T1 is COMPLETED)",
        )
        fun publishesTheEventOfACopyThatStoppedBeforePublishingIt(
            @TempDir logs: Path,
        ) {
            val answer =
                whileKafkaIsDown {
                    val log = logs.resolve("second-copy.log")
                    val secondCopy = startSecondCopy(log)
                    try {
                        sendFiftyTo(portOf(log))
                    } finally {
                        secondCopy.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
                    }
                }

            withClue(answer.body()) { answer.statusCode() shouldBe 201 }
            val t1 = json.readTree(answer.body())
            t1.required("state").asString() shouldBe "COMPLETED"
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            // The relay may be in one of its pauses, which grow to 10 seconds (Q7).
            assertPublished(
                listOf(Event(t1.required("id").asString(), COMPLETED)),
                within = Duration.ofSeconds(30),
            )
        }

        // The ledger answers Anna's request only once the recovery job has asked for T1 too, and then answers both.
        // The last event is one that the job itself causes: it finishes one transfer after another, so by then it has
        // done all it does for T1.
        @Test
        @DisplayName(
            "The one where Anna's request and the recovery job both get the ledger's answer for T1. T1 is completed " +
                "once, and there is one event.",
        )
        fun publishesOneEventWhenTheRequestAndTheRecoveryJobBothGetTheAnswer() {
            // The service's first request of all signs in at Keycloak too, and Anna waits only 1.5 seconds.
            anotherCustomerSends()
            val bothHaveAsked = CountDownLatch(2)
            beforeAHeldAnswer = {
                // After a minute the job takes a transfer that is still being booked.
                if (bothHaveAsked.count == 2L) clock.moveForward(Duration.ofMinutes(1))
                bothHaveAsked.countDown()
                bothHaveAsked.await(5, TimeUnit.SECONDS)
            }
            ledgerAnswersAnna(moneyMoves().withTransformers(HELD_ANSWER, LedgerBalances.NAME))

            val sent = annaSendsFifty()

            val t1 = bookingsAskedFor().last()
            bookingsAskedFor().count { it == t1 } shouldBe 2
            withClue(body(sent)) { sent.response.status shouldBe 201 }
            body(sent).required("id").asString() shouldBe t1
            stateOf(t1) shouldBe "COMPLETED"
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            assertPublished(listOf(Event(t1, COMPLETED)), last = ::recoveryJobFinishesATransferOfAnotherCustomer)
        }

        // That `ledger.entries` has the events of T1 already is the ledger's promise (publish-journal-entries.md Rule
        // 1). Here the ledger is a stand-in, and its balances show that it has booked T1.
        @Test
        @DisplayName(
            "Counter-example: The one where the ledger has booked T1, but its answer was lost. The events of " +
                "`ledger.entries` are already published, and the one of T1 is not, because `transfers-service` does " +
                "not know the outcome yet. The two topics promise no order between them.",
        )
        fun publishesNothingWhileTheAnswerIsLost() {
            ledgerAnswersAnna(
                aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER).withTransformers(LedgerBalances.NAME),
            )

            val sent = annaSendsFifty()

            sent.response.status shouldBe 202
            val t1 = body(sent).required("id").asString()
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            assertPublished(emptyList())
            stateOf(t1) shouldBe "PENDING"
        }

        private fun typeOf(outcome: String) =
            when (outcome) {
                "completed" -> COMPLETED
                "rejected" -> "TRANSFER_REJECTED"
                "reversed" -> REVERSED
                else -> error(outcome)
            }

        /** John has sent some of the money on, so he no longer has the 50.00 EUR to give back. */
        private fun cannotBeReversed(t1: String) {
            val elsewhere = UUID.randomUUID().toString()
            ledgerHasAccount(elsewhere, owner = UUID.randomUUID().toString(), balanceMinor = 0)
            send(johnsAccount, elsewhere, 1000, sender = john).response.status shouldBe 201
            assertRefused(askForReversal(t1), 422, "INSUFFICIENT_FUNDS")
            stateOf(t1) shouldBe "COMPLETED"
        }

        private fun annaSendsT1Twice(): String {
            val key = UUID.randomUUID().toString()
            val t1 = annaSendsT1(key)
            val repeat = annaSendsFifty(key)
            repeat.response.status shouldBe 201
            repeat.response.getHeader(REPLAYED) shouldBe "true"
            body(repeat).required("id").asString() shouldBe t1
            return t1
        }

        /** With 0.00 EUR, and to an account that the ledger does not know. */
        private fun annaIsRefusedAtTheDoor() {
            assertRefused(send(annasAccount, johnsAccount, 0), 400, "VALIDATION_FAILED")
            val missing = UUID.randomUUID().toString()
            ledger.stubFor(
                get("/internal/customer-accounts/$missing")
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo(AS_THE_SERVICE))
                    .willReturn(problem(404, "ACCOUNT_NOT_FOUND")),
            )
            assertRefused(send(annasAccount, missing, 5000), 422, "ACCOUNT_NOT_FOUND")
            bookingsAskedFor() shouldBe emptyList()
        }

        /**
         * After 2.5 seconds: too late for Anna, who waits 1.5 seconds, and for the recovery job, which waits 2. So T1
         * stays PENDING until the test lets the ledger answer in time again.
         */
        private fun annaSendsT1AndTheAnswerComesTooLate(): String {
            val tooLate = ledgerAnswersAnna(moneyMoves().withFixedDelay(2500))
            val sent = annaSendsFifty()
            sent.response.status shouldBe 202
            val t1 = body(sent).required("id").asString()
            assertPublished(emptyList())
            stateOf(t1) shouldBe "PENDING"

            ledger.removeStub(tooLate)
            whileTimePasses("the recovery job finishes T1").until { stateOf(t1) == "COMPLETED" }
            return t1
        }

        /** Cuts the database connection of [request] while it waits to store what the ledger has answered. */
        private fun stopWhileTheAnswerIsStored(request: () -> MvcTestResult): MvcTestResult =
            dataSource.connection.use { lock ->
                lock.autoCommit = false
                val lockHolder = CompletableFuture<Int>()
                beforeAHeldAnswer = { lockHolder.complete(lockTransfer(lock, it)) }
                val held = ledgerAnswersAnna(moneyMoves().withTransformers(HELD_ANSWER, LedgerBalances.NAME))
                try {
                    val sent = CompletableFuture.supplyAsync(request)
                    val waiting = sessionWaitingFor(lockHolder.get(5, TimeUnit.SECONDS))
                    JdbcClient
                        .create(dataSource)
                        .sql("SELECT pg_terminate_backend(:pid)")
                        .param("pid", waiting)
                        .query(Boolean::class.java)
                        .single() shouldBe true
                    sent.get(10, TimeUnit.SECONDS)
                } finally {
                    lock.rollback()
                    ledger.removeStub(held)
                }
            }

        /** Locks the transfer until the transaction ends, and returns the session that holds it. */
        private fun lockTransfer(
            connection: Connection,
            id: String,
        ): Int =
            connection.prepareStatement("SELECT pg_backend_pid() FROM transfer WHERE id = ?::uuid FOR UPDATE").use {
                it.setString(1, id)
                it.executeQuery().use { row ->
                    row.next() shouldBe true
                    row.getInt(1)
                }
            }
    }

    @Nested
    @DisplayName("Rule 2: Must say in each event what was sent and how it ended")
    inner class Rule2 {
        // Amounts are in minor units. The time has a field of its own for each outcome, as `reversedAt` in the API.
        // That each event has its own id is checked too: two events with the same id would count as one.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            delimiter = '|',
            nullValues = ["-"],
            value = [
                // transfer                     | event              | amount | fee | why                | time
                "T1                             | TRANSFER_COMPLETED | 5000   | 50  | -                  | completedAt",
                "T1, reversed later             | TRANSFER_REVERSED  | 5000   | 50  | -                  | reversedAt",
                "T2, sent with too little money | TRANSFER_REJECTED  | 5000   | 50  | INSUFFICIENT_FUNDS | rejectedAt",
                "T3, all of her 0.30 EUR        | TRANSFER_COMPLETED | 30     | 0   | -                  | completedAt",
            ],
        )
        fun saysWhatWasSentAndHowItEnded(
            transfer: String,
            type: String,
            amountMinor: Long,
            feeMinor: Long,
            why: String?,
            time: String,
        ) {
            val before = clock.instant().truncatedTo(ChronoUnit.MICROS)
            val id =
                when (transfer) {
                    "T1" -> annaSendsT1()
                    "T1, reversed later" -> annaSendsT1().also(::officerReverses)
                    "T2, sent with too little money" -> annaSendsMoreThanSheHas()
                    "T3, all of her 0.30 EUR" -> annaSendsAllOfThirtyCents()
                    else -> error(transfer)
                }
            val after = clock.instant()

            val event = eventOf(id, type)

            contentOf(event) shouldBe Content(id, annasAccount, johnsAccount, amountMinor, feeMinor, "EUR", why)
            timeIn(event, "createdAt") shouldBe timeIn(lookUp(id), "createdAt")
            val at = timeIn(event, time).shouldNotBeNull()
            when (time) {
                "completedAt" -> at shouldBe Instant.parse(BOOKED_AT)
                "reversedAt" -> at shouldBe Instant.parse(REVERSED_AT)
                else -> at.shouldBeBetween(before, after) // the ledger booked nothing: the service's own time
            }
        }

        @Test
        @DisplayName(
            "The one where a consumer reads only the reversed event of T1, and never read the completed one. It " +
                "still knows the accounts, the amount and the fee, because each event says everything about its " +
                "transfer.",
        )
        fun saysEverythingAboutTheTransferInTheReversedEventAlone() {
            val t1 = annaSendsT1().also(::officerReverses)

            val onlyOneRead = eventOf(t1, REVERSED)

            contentOf(onlyOneRead) shouldBe Content(t1, annasAccount, johnsAccount, 5000, 50, "EUR", null)
        }

        @Test
        @DisplayName(
            "Counter-example: The one where a bank officer reversed T1 with the reason \"Sent twice by mistake, " +
                "customer called\". The event says neither who reversed it nor why: the reason is a note for the " +
                "bank and may name John or a suspicion (`reverse-transfer.md` Q8).",
        )
        fun saysNeitherWhoReversedTheTransferNorWhy() {
            val t1 = annaSendsT1().also(::officerReverses)

            val event = eventOf(t1, REVERSED).toString()

            // The accounts are named, but no customer either (Q4).
            listOf(annasAccount, johnsAccount).forEach { event shouldContain it }
            listOf(officer, REASON, anna, john).forEach { event shouldNotContain it }
        }

        // The real ledger answers a repeated booking with the time of the first one, and so does this one.
        @Test
        @DisplayName(
            "Decided (Q5, 2026-12-31): the time of a completed transfer is when the ledger booked it. Example: the " +
                "ledger booked T1 at 10:00:00, its answer was lost, and the recovery job learned of it at 10:00:05. " +
                "The event says 10:00:00",
        )
        fun saysWhenTheLedgerBookedItAndNotWhenTheServiceLearnedOfIt() {
            val lost = aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER).withTransformers(LedgerBalances.NAME)

            val t1 = annaSendsAndTheRecoveryJobFinishes(firstAnswer = lost)

            timeIn(eventOf(t1, COMPLETED), "completedAt") shouldBe Instant.parse(BOOKED_AT)
        }

        @Test
        @DisplayName(
            "Decided (Q5, 2026-12-31): a booking answer without the time decides nothing, so the transfer is PENDING " +
                "and the recovery job asks again",
        )
        fun decidesNothingWhenTheLedgerDoesNotSayWhenItBooked() {
            val withoutATime =
                okJson("""{"id": "${UUID.randomUUID()}", "postings": []}""")
                    .withStatus(201)
                    .withTransformers(LedgerBalances.NAME)

            val t1 = annaSendsAndTheRecoveryJobFinishes(firstAnswer = withoutATime)

            timeIn(eventOf(t1, COMPLETED), "completedAt") shouldBe Instant.parse(BOOKED_AT)
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
        }

        /** T1 is PENDING after the [firstAnswer]. Then the ledger answers as usual, and the job completes T1. */
        private fun annaSendsAndTheRecoveryJobFinishes(firstAnswer: ResponseDefinitionBuilder): String {
            val first = ledgerAnswersAnna(firstAnswer)
            val sent = annaSendsFifty()
            sent.response.status to body(sent).path("state").asString(null) shouldBe (202 to "PENDING")
            val t1 = body(sent).required("id").asString()
            ledger.removeStub(first)
            whileTimePasses("the recovery job finishes T1").until { stateOf(t1) == "COMPLETED" }
            return t1
        }

        /** She holds no more than the fee, so there is none (`send-transfer.md` Q7). */
        private fun annaSendsAllOfThirtyCents(): String {
            ledgerHasAccount(annasAccount, owner = anna, balanceMinor = 30)
            val sent = send(annasAccount, johnsAccount, 30)
            sent.response.status shouldBe 201
            return body(sent).required("id").asString()
        }

        /** The transfer's only event of this [type], once it has arrived. */
        private fun eventOf(
            id: String,
            type: String,
        ): JsonNode =
            await("the event of $id is published")
                .atMost(PUBLISHED_WITHIN)
                .pollInterval(Duration.ofMillis(200))
                .until(
                    {
                        publishedNow()
                            .filter { it.key() == id }
                            .map { json.readTree(it.value()) }
                            .filter { it.path("type").asString("") == type }
                    },
                    { it.isNotEmpty() },
                ).single()

        private fun contentOf(event: JsonNode) =
            Content(
                transferId = event.path("transferId").asString(null),
                fromAccountId = event.path("fromAccountId").asString(null),
                toAccountId = event.path("toAccountId").asString(null),
                amountMinor = event.get("amountMinor")?.longValue(),
                feeMinor = event.get("feeMinor")?.longValue(),
                currency = event.path("currency").asString(null),
                rejectionReason = event.path("rejectionReason").asString(null),
            )

        private fun timeIn(
            json: JsonNode,
            field: String,
        ): Instant? = json.path(field).asString(null)?.let(Instant::parse)
    }

    /** What an event says besides its type and its times. Null for what it does not say. */
    private data class Content(
        val transferId: String?,
        val fromAccountId: String?,
        val toAccountId: String?,
        val amountMinor: Long?,
        val feeMinor: Long?,
        val currency: String?,
        val rejectionReason: String?,
    )

    @Nested
    @DisplayName("Rule 3: Must publish the events of one transfer in the order they happened")
    inner class Rule3 {
        // The counter-example (a consumer reads the event of T2 before the one of T1) has no test: it says that no
        // order is promised between transfers, and a promise that is not made cannot fail.

        // A second copy of the service runs as its own process. Kafka is silent for a moment, so the relays of both
        // copies have the time to take the same events. Only one may publish at a time (Q7). Nothing stops here, so
        // there is no reason for a repeat either, and the consumer must read exactly these two messages.
        @Test
        @DisplayName(
            """The one where T1 is completed and reversed a moment later. Every consumer reads "completed" first, """ +
                """then "reversed", even if several copies of `transfers-service` are running.""",
        )
        fun publishesCompletedBeforeReversedWhileTwoCopiesRun(
            @TempDir logs: Path,
        ) {
            val secondCopy = startSecondCopy(logs.resolve("second-copy.log"))
            try {
                val t1 =
                    whileKafkaIsDown {
                        annaSendsT1().also(::officerReverses).also { awaitRelayWaitingForKafka() }
                    }

                messagesAbout(t1).map(::typeIn) shouldBe listOf(COMPLETED, REVERSED)
                secondCopy.isAlive shouldBe true
            } finally {
                secondCopy.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
            }
        }

        // For a while, Kafka refuses the completed event of T1 and would take the reversed one, which is a few bytes
        // shorter. So a relay that went on to the next event would publish it.
        @Test
        @DisplayName(
            "The one where the completed event of T1 cannot be published at the first attempt. The reversed event " +
                "waits for it, and does not overtake.",
        )
        fun neverLetsTheReversedEventOvertakeTheCompletedOne() {
            ledger.stubFor(post(REVERSALS).atPriority(1).willReturn(moneyMoves(bookedAt = "2026-12-31T11:30:00Z")))
            val earlier = annaSendsT1().also(::officerReverses)
            val messages = messagesAbout(earlier)
            messages.map(::typeIn) shouldBe listOf(COMPLETED, REVERSED)
            val (completed, reversed) = messages

            val t1 =
                whileKafkaTakesOnly(reversed, butNot = completed) {
                    val t1 = annaSendsT1().also(::officerReverses)
                    // Several runs of the relay, each of which tries the completed event again.
                    await("nothing overtakes").during(Duration.ofSeconds(1)).atMost(FINISHED).until {
                        messagesNow().none { it.key() == t1 }
                    }
                    t1
                }

            messagesAbout(t1).map(::typeIn) shouldBe listOf(COMPLETED, REVERSED)
        }

        /** Sets the topic's largest message between the two, and sends copies of them to be sure that Kafka obeys. */
        private fun <T> whileKafkaTakesOnly(
            accepted: ConsumerRecord<String, String>,
            butNot: ConsumerRecord<String, String>,
            work: () -> T,
        ): T =
            try {
                setLargestMessage(AROUND_THE_JSON + (accepted.value().length + butNot.value().length) / 2)
                await("Kafka refuses the longer message").atMost(FINISHED).until { !kafkaTakesACopyOf(butNot) }
                kafkaTakesACopyOf(accepted) shouldBe true
                work()
            } finally {
                setLargestMessage(KAFKAS_DEFAULT)
            }

        private fun setLargestMessage(bytes: Int) {
            val limit = AlterConfigOp(ConfigEntry("max.message.bytes", "$bytes"), AlterConfigOp.OpType.SET)
            val change = mapOf(ConfigResource(ConfigResource.Type.TOPIC, TOPIC) to listOf(limit))
            Admin.create(mapOf<String, Any>(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers)).use {
                it.incrementalAlterConfigs(change).all().get(10, TimeUnit.SECONDS)
            }
        }

        /** To a consumer, the copy is a repeat: it has the same event id. */
        private fun kafkaTakesACopyOf(message: ConsumerRecord<String, String>): Boolean {
            val copy = ProducerRecord(TOPIC, null, message.key(), message.value(), message.headers())
            val settings = mapOf<String, Any>(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers)
            return KafkaProducer(settings, StringSerializer(), StringSerializer()).use {
                try {
                    it.send(copy).get(10, TimeUnit.SECONDS)
                    true
                } catch (ex: ExecutionException) {
                    ex.cause.shouldBeInstanceOf<RecordTooLargeException>()
                    false
                }
            }
        }
    }

    @Nested
    @DisplayName("Rule 4: Must publish each event at least once, with the same id every time")
    inner class Rule4 {
        // Balances are in minor units. More events than ids means a repeat, and as many ids as events means none.
        // Transfers of another customer prove that nothing more comes: a relay that did not note an event would send
        // it again before theirs. The second transfer costs Anna 50.50 EUR too, so she holds 101.00 EUR in that row.
        @ParameterizedTest(name = "{0}: {1} events with {2} different ids")
        @CsvSource(
            delimiter = '|',
            value = [
                // what happens                                       | events | ids | Anna | John  | FEE
                // the event once
                "Kafka takes the event, and the relay notes it as published | 1 | 1  | 4950 | 5000  | 50",
                // the event twice, with the same event id and the same content
                "Kafka takes the event, and `transfers-service` stops before noting it | 2 | 1 | 4950 | 5000 | 50",
                // another event with another id: two transfers, not a repeat
                "Anna sends the same amount to John again with a new request key | 2 | 2 | 0 | 10000 | 100",
            ],
        )
        fun publishesEachEventAtLeastOnceWithTheSameId(
            whatHappens: String,
            events: Int,
            ids: Int,
            annasMinor: Long,
            johnsMinor: Long,
            feeMinor: Long,
            @TempDir logs: Path,
        ) {
            val transfers =
                when (whatHappens) {
                    "Kafka takes the event, and the relay notes it as published" -> {
                        listOf(annaSendsT1())
                    }

                    "Kafka takes the event, and `transfers-service` stops before noting it" -> {
                        listOf(annaSendsT1AndItsEventIsNotNoted(logs.resolve("second-copy.log")))
                    }

                    "Anna sends the same amount to John again with a new request key" -> {
                        ledgerHasAccount(annasAccount, owner = anna, balanceMinor = 10_100)
                        listOf(annaSendsT1(), annaSendsT1())
                    }

                    else -> {
                        error(whatHappens)
                    }
                }

            val read = transfers.flatMap(::messagesAbout)
            read.map { typeIn(it) to json.readTree(it.value()).path("amountMinor").asLong() } shouldBe
                List(events) { COMPLETED to 5000L }
            read.distinctBy(::eventId).size shouldBe ids
            read.distinctBy { it.value() }.size shouldBe ids
            balancesNow() shouldBe listOf(annasMinor, johnsMinor, feeMinor)
        }

        /**
         * A second copy of the service publishes the event of T1, and is killed when Kafka has taken it and the copy
         * waits to note that, because the test holds the event's row. Meanwhile the test holds every database
         * connection of the copy it runs in, so that one cannot publish the event instead; it does so after the kill.
         */
        private fun annaSendsT1AndItsEventIsNotNoted(log: Path): String {
            val secondCopy = startSecondCopy(log)
            val pool = mutableListOf<Connection>()
            try {
                val locks = dataSource.connection.also(pool::add)
                ask(locks, "SELECT pg_advisory_lock(hashtextextended('outbox-relay:$TOPIC', 0))")
                val t1 = annaSendsT1()
                locks.autoCommit = false
                val lockHolder = lockWaitingEventOf(t1, locks)
                takeRemainingConnections(pool)
                ask(locks, "SELECT pg_advisory_unlock_all()")

                val database = JdbcClient.create(SingleConnectionDataSource(pool.last(), true))
                val publisher = sessionWaitingFor(lockHolder, database)
                messagesNow().filter { it.key() == t1 }.map(::typeIn) shouldBe listOf(COMPLETED)

                secondCopy.destroyForcibly().waitFor(10, TimeUnit.SECONDS) shouldBe true
                // PostgreSQL has the copy's note already, and would write it once the row is free: end that session.
                database
                    .sql("SELECT pg_terminate_backend(:pid, 5000)")
                    .param("pid", publisher)
                    .query(Boolean::class.java)
                    .single() shouldBe true
                return t1
            } finally {
                secondCopy.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
                pool.firstOrNull()?.let { ask(it, "SELECT pg_advisory_unlock_all()") }
                // Closing rolls back what is open, and with it the lock on the row.
                pool.forEach(Connection::close)
            }
        }

        private fun ask(
            connection: Connection,
            sql: String,
        ) = connection.createStatement().use { it.execute(sql) }

        /** Locks the event until the transaction ends, and returns the session that holds it. */
        private fun lockWaitingEventOf(
            transfer: String,
            connection: Connection,
        ): Int =
            connection
                .prepareStatement(
                    "SELECT pg_backend_pid() FROM outbox_event " +
                        "WHERE event_key = ?::uuid AND published_at IS NULL FOR UPDATE",
                ).use {
                    it.setString(1, transfer)
                    it.executeQuery().use { row ->
                        row.next() shouldBe true
                        row.getInt(1)
                    }
                }
    }

    @Nested
    @DisplayName("Rule 5: Must send and reverse transfers as usual while events cannot be published")
    inner class Rule5 {
        @ParameterizedTest(name = "Kafka is {0}, Anna sends 50.00 EUR: {1}")
        @CsvSource(
            delimiter = '|',
            value = [
                // Kafka | Anna sends 50.00 EUR
                "running | COMPLETED", // published
                "down    | COMPLETED", // kept, and published when Kafka is back
            ],
        )
        fun sendsAsUsualWhetherKafkaRunsOrNot(
            kafkaIs: String,
            state: String,
        ) {
            val send = { atOnce { annaSendsFifty() } }

            val sent = if (kafkaIs == "down") whileKafkaIsDown(send) else send()

            sent.response.status shouldBe 201
            sent.response.getHeader(REPLAYED) shouldBe null
            val answer = json.convertValue(body(sent), Map::class.java)
            answer - listOf("id", "createdAt") shouldBe
                mapOf(
                    "state" to state,
                    "fromAccountId" to annasAccount,
                    "toAccountId" to johnsAccount,
                    "amountMinor" to 5000,
                    "feeMinor" to 50,
                    "currency" to "EUR",
                )
            balancesNow() shouldBe listOf(4950L, 5000L, 50L)
            assertPublished(listOf(Event("${answer["id"]}", COMPLETED)), within = AFTER_AN_OUTAGE)
        }

        @Test
        @DisplayName(
            "The one where Kafka is down while T1 is sent and then reversed. Both work at once. When Kafka is back, " +
                "both events are published without anyone stepping in, in order.",
        )
        fun publishesBothEventsInOrderAfterAnOutage() {
            val t1 =
                whileKafkaIsDown {
                    val t1 = atOnce { annaSendsT1() }
                    atOnce { officerReverses(t1) }
                    t1
                }

            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
            // A repeat after an outage is allowed (Rule 4).
            messagesAbout(t1).distinctBy(::eventId).map(::typeIn) shouldBe listOf(COMPLETED, REVERSED)
        }

        // A second copy of the service starts, sends T1 and publishes. The one this test runs in has no database
        // connection until the event has arrived, so it cannot publish it instead.
        @Test
        @DisplayName(
            "The one where Kafka is down when `transfers-service` starts. The service starts, sends T1 as usual, and " +
                "publishes its event once Kafka is back.",
        )
        fun startsAndSendsWhileKafkaIsDownAndPublishesLater(
            @TempDir logs: Path,
        ) {
            val log = logs.resolve("second-copy.log")
            // Nothing else may wait, or this copy's relay would hold the lock.
            assertPublished(emptyList())
            var secondCopy: Process? = null
            val pool = mutableListOf<Connection>()
            try {
                val answer =
                    whileKafkaIsDown {
                        secondCopy = startSecondCopy(log)
                        takeRemainingConnections(pool)
                        atOnce { sendFiftyTo(portOf(log)) }
                    }

                withClue(answer.body()) { answer.statusCode() shouldBe 201 }
                val t1 = json.readTree(answer.body())
                t1.required("state").asString() shouldBe "COMPLETED"
                balancesNow() shouldBe listOf(4950L, 5000L, 50L)
                val id = t1.required("id").asString()
                await("the new copy publishes T1")
                    .atMost(AFTER_AN_OUTAGE)
                    .pollInterval(Duration.ofMillis(200))
                    .until({ publishedNow().filter { it.key() == id }.map(::typeIn) }, { it == listOf(COMPLETED) })
            } finally {
                pool.forEach(Connection::close)
                secondCopy?.destroyForcibly()?.waitFor(10, TimeUnit.SECONDS)
            }
        }

        // The recovery job must not wait for the relay. The relay already waits for Kafka, with the event of T1, when
        // the job has something to do.
        @Test
        @DisplayName(
            "The one where a transfer is PENDING while Kafka is down. The recovery job finishes it as usual. Its " +
                "event, and those that were waiting before it, are published when Kafka is back.",
        )
        fun finishesAPendingTransferWhileTheRelayWaitsForKafka() {
            val (t1, finished) =
                whileKafkaIsDown {
                    val t1 = annaSendsT1()
                    awaitRelayWaitingForKafka()
                    t1 to recoveryJobFinishesATransferOfAnotherCustomer()
                }

            // The relay may be in one of its pauses, which grow to 10 seconds (Q7).
            assertPublished(listOf(Event(t1, COMPLETED)), within = Duration.ofSeconds(30), last = { finished })
        }

        // The ledger still says whose the accounts are, or there would be no transfer at all (send-transfer.md Q13),
        // but it does not answer the booking. Six minutes pass on the service's clock.
        @Test
        @DisplayName(
            "Counter-example: The one where the ledger is down as well. The transfer is PENDING, so there is no " +
                "event that waits for Kafka. No alert about late events is raised; `send-transfer.md` Q10 has its " +
                "own alert for the transfer.",
        )
        fun raisesNoAlertForATransferThatIsStillPending() {
            // An event that waited already would rightly raise one.
            assertPublished(emptyList())
            ledgerAnswersAnna(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))

            val t1 =
                ServiceLog().use { log ->
                    whileKafkaIsDown {
                        val sent = annaSendsFifty()
                        sent.response.status shouldBe 202
                        clock.moveForward(Duration.ofMinutes(6))
                        log.staysAt(0, Level.ERROR)
                        body(sent).required("id").asString()
                    }
                }

            stateOf(t1) shouldBe "PENDING"
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
            assertPublished(emptyList(), within = AFTER_AN_OUTAGE)
        }

        // Kafka does not even answer here, so an alert that waits for the attempt to end comes too late. The ledger's
        // booking times are long ago (BOOKED_AT): what counts is how long the event has waited.
        @Test
        @DisplayName(
            "Decided (Q7, 2026-12-31): one ERROR line once the oldest waiting event is 5 minutes old, and one INFO " +
                "line when that is over (its Q13)",
        )
        fun alertsOnceWhenTheOldestWaitingEventIsFiveMinutesOld() {
            assertPublished(emptyList())
            ServiceLog().use { log ->
                val t1 =
                    whileKafkaIsDown {
                        val t1 = annaSendsT1()
                        clock.moveForward(Duration.ofMinutes(4))
                        // A second event, 4 minutes younger: the alert must go by the older one.
                        officerReverses(t1)
                        log.staysAt(0, Level.ERROR)

                        clock.moveForward(Duration.ofMinutes(1))
                        log.reaches(1, Level.ERROR)
                        log.staysAt(1, Level.ERROR)
                        t1
                    }

                log.lines(Level.ERROR).single().let {
                    it shouldContain "5 minutes"
                    it shouldContain "2 events"
                }
                messagesAbout(t1).distinctBy(::eventId).map(::typeIn) shouldBe listOf(COMPLETED, REVERSED)
                log.reaches(1, Level.INFO)
                log.staysAt(1, Level.INFO)
                log.lines(Level.ERROR).size shouldBe 1
            }
        }

        // Kafka removes events by age or by size; -1 is no limit.
        @Test
        @DisplayName("Decided (Q7, 2026-12-31): the topic keeps its events without a limit (its Q9)")
        fun keepsTheEventsOnTheTopicWithoutALimit() {
            // The topic exists for certain once something is published.
            assertPublished(emptyList())

            val topic = ConfigResource(ConfigResource.Type.TOPIC, TOPIC)
            val connection = mapOf<String, Any>(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers)
            Admin.create(connection).use { admin ->
                await("the topic has no limit").atMost(FINISHED).untilAsserted {
                    val all = admin.describeConfigs(listOf(topic)).all().get(10, TimeUnit.SECONDS)
                    val settings = all.getValue(topic)
                    settings.get("cleanup.policy").value() shouldBe "delete"
                    settings.get("retention.ms").value() shouldBe "-1"
                    settings.get("retention.bytes").value() shouldBe "-1"
                }
            }
        }

        /** Far less than the minutes a send to Kafka may take, so a request that waited for Kafka fails. */
        private fun <T> atOnce(ask: () -> T): T {
            val (answer, time) = measureTimedValue(ask)
            time shouldBeLessThan 5.seconds
            return answer
        }

        // The copy that disappears is a stand-in: a container that holds the relay's lock. Cut off from its network, it
        // can neither answer the database nor tell it that it stopped. Nothing is published while it holds the lock,
        // which also proves that it is the lock the relay asks for. In the second row, its statement waits for a lock
        // that the test holds, so the database answers it only after it was cut off.
        @ParameterizedTest(name = "its host disappears {0}")
        @ValueSource(strings = [WHILE_IDLE, WHILE_ANSWERED])
        @DisplayName(
            "Decided (Q7, 2026-12-31): one relay publishes at a time, and another copy takes over within one minute",
        )
        fun takesOverWithinAMinuteWhenTheHostOfTheFirstCopyDisappears(moment: String) {
            dataSource.connection.use { answer ->
                answer.autoCommit = false
                val answerHolder = holdBackTheAnswer(answer)
                withCopyThatHoldsTheRelaysLock(thenAsks = moment == WHILE_ANSWERED) { firstCopy ->
                    if (moment == WHILE_ANSWERED) sessionWaitingFor(answerHolder)
                    val t1 = annaSendsT1()
                    await("nothing is published").during(Duration.ofSeconds(1)).atMost(FINISHED).until {
                        publishedNow().none { it.key() == t1 }
                    }

                    cutOffFromItsNetwork(firstCopy)
                    answer.rollback()

                    await("another copy takes over")
                        .atMost(Duration.ofMinutes(1))
                        .pollInterval(Duration.ofSeconds(1))
                        .until { publishedNow().any { it.key() == t1 } }
                }
            }
        }

        /** Takes the lock that the first copy's statement waits for, and returns the session that holds it. */
        private fun holdBackTheAnswer(connection: Connection): Int =
            connection.createStatement().use {
                it.executeQuery("SELECT pg_backend_pid(), pg_advisory_xact_lock($ANSWER_LOCK)").use { row ->
                    row.next() shouldBe true
                    row.getInt(1)
                }
            }

        /** Its session stays open after it took the lock, as the relay's does while it waits for Kafka. */
        private fun withCopyThatHoldsTheRelaysLock(
            thenAsks: Boolean,
            work: (GenericContainer<*>) -> Unit,
        ) {
            val next = if (thenAsks) "SELECT pg_advisory_lock($ANSWER_LOCK);" else ""
            val statements = "SELECT pg_advisory_lock(hashtextextended('outbox-relay:$TOPIC', 0)); $next"
            val firstCopy =
                GenericContainer(postgres.dockerImageName)
                    .withEnv("PGHOST", networksOf(postgres).values.first().ipAddress)
                    .withEnv("PGDATABASE", postgres.databaseName)
                    .withEnv("PGUSER", postgres.username)
                    .withEnv("PGPASSWORD", postgres.password)
                    .withEnv("PGAPPNAME", FIRST_COPY)
                    .withCommand("sh", "-c", """(echo "$statements"; sleep 600) | psql""")
            val jdbc = JdbcClient.create(dataSource)
            try {
                firstCopy.start()
                await("the first copy holds the relay's lock").atMost(Duration.ofSeconds(20)).until {
                    jdbc
                        .sql(
                            "SELECT count(*) FROM pg_locks JOIN pg_stat_activity USING (pid) " +
                                "WHERE locktype = 'advisory' AND granted AND application_name = '$FIRST_COPY'",
                        ).query(Int::class.javaObjectType)
                        .single() == 1
                }
                work(firstCopy)
            } finally {
                firstCopy.stop()
                // If nobody noticed that its host is gone, its lock would stop every test after this one.
                jdbc
                    .sql(
                        "SELECT pg_terminate_backend(pid) FROM pg_stat_activity " +
                            "WHERE application_name = '$FIRST_COPY'",
                    ).query(Boolean::class.javaObjectType)
                    .list()
            }
        }

        private fun cutOffFromItsNetwork(container: GenericContainer<*>) =
            networksOf(container).keys.forEach {
                container.dockerClient
                    .disconnectFromNetworkCmd()
                    .withNetworkId(it)
                    .withContainerId(container.containerId)
                    .withForce(true)
                    .exec()
            }

        /** By name. A container that names none is on the default network, as the database's is. */
        private fun networksOf(container: GenericContainer<*>) =
            container.dockerClient
                .inspectContainerCmd(container.containerId)
                .exec()
                .networkSettings.networks
    }

    /** What the service's own classes log about `transfers.events`, as an operator's tools would read it. */
    private class ServiceLog :
        AppenderBase<ILoggingEvent>(),
        AutoCloseable {
        private val logger = LoggerFactory.getLogger("io.github.alexandervoyuev.ledgerpayments.transfers") as Logger
        private val events = CopyOnWriteArrayList<ILoggingEvent>()

        init {
            context = logger.loggerContext
            start()
            logger.addAppender(this)
        }

        override fun append(event: ILoggingEvent) {
            events += event
        }

        fun lines(level: Level): List<String> =
            events.filter { it.level == level && TOPIC in it.formattedMessage }.map { it.formattedMessage }

        fun reaches(
            count: Int,
            level: Level,
        ) = await("$count lines of $level about $TOPIC").atMost(FINISHED).until { lines(level).size == count }

        /** For longer than the 5 seconds between two checks of the ledger's alert, which this one follows (Q7). */
        fun staysAt(
            count: Int,
            level: Level,
        ) = await("still $count lines of $level about $TOPIC")
            .during(Duration.ofSeconds(6))
            .atMost(FINISHED)
            .until { lines(level).size == count }

        override fun close() {
            logger.detachAppender(this)
            stop()
        }
    }

    @Nested
    @DisplayName("Rule 6: Must keep an event until it is published, and clean it up later")
    inner class Rule6 {
        // Q8 (transfers from before this story are not published) has no test: no request can make such a transfer.

        // The days pass on the service's clock. An event that is kept looks the same as a clean-up that never ran, so
        // in every row another customer's event was published more than 7 days ago: once it is removed, the clean-up
        // has run. The outbox has no API, so the tests look into its table.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            delimiter = '|',
            value = [
                // event                                | outcome                 | T1's events in the outbox
                "published 6 days ago                   | kept in the outbox      | 1",
                "published more than 7 days ago         | removed from the outbox | 0",
                "stored 8 days ago, still not published | kept, however old       | 1",
            ],
        )
        fun removesAnEventOnlyOnceItWasPublishedMoreThanSevenDaysAgo(
            event: String,
            @Suppress("UNUSED_PARAMETER") outcome: String,
            inOutbox: Int,
        ) {
            val older = anotherCustomerSends().also(::awaitNotedAsPublished)

            val t1 =
                when (event) {
                    "published 6 days ago" -> {
                        clock.moveForward(Duration.ofDays(1).plusSeconds(1))
                        val t1 = annaSendsT1().also(::awaitNotedAsPublished)
                        clock.moveForward(Duration.ofDays(6))
                        awaitRemovedFromOutbox(older)
                        t1
                    }

                    "published more than 7 days ago" -> {
                        val t1 = annaSendsT1().also(::awaitNotedAsPublished)
                        clock.moveForward(Duration.ofDays(7).plusSeconds(1))
                        awaitRemovedFromOutbox(older)
                        t1
                    }

                    "stored 8 days ago, still not published" -> {
                        whileKafkaIsDown {
                            val t1 = annaSendsT1()
                            clock.moveForward(Duration.ofDays(8))
                            awaitRemovedFromOutbox(older)
                            inOutbox(t1, "published_at IS NULL") shouldBe 1
                            t1
                        }
                    }

                    else -> {
                        error(event)
                    }
                }

            inOutbox(t1) shouldBe inOutbox
            // Removed or kept, it was published: the late one too, once Kafka is back.
            messagesAbout(t1).distinctBy(::eventId).map(::typeIn) shouldBe listOf(COMPLETED)
        }

        @Test
        @DisplayName(
            "Counter-example: The one where the events of T1 have been removed from the outbox. T1 is unchanged, and " +
                "Anna can still look it up: the outbox is a queue, and the transfer is the record.",
        )
        fun changesNothingAboutTheTransferWhenItsEventsAreRemoved() {
            val t1 = annaSendsT1().also(::officerReverses)
            awaitNotedAsPublished(t1, events = 2)
            val before = lookUp(t1)
            before.required("state").asString() shouldBe "REVERSED"

            clock.moveForward(Duration.ofDays(7).plusSeconds(1))
            awaitRemovedFromOutbox(t1)

            lookUp(t1) shouldBe before
            balancesNow() shouldBe listOf(10_000L, 0L, 0L)
        }

        private fun awaitNotedAsPublished(transfer: String) = awaitNotedAsPublished(transfer, events = 1)

        private fun awaitNotedAsPublished(
            transfer: String,
            events: Int,
        ) = await("the relay notes $events events of $transfer as published")
            .atMost(AFTER_AN_OUTAGE)
            .until { inOutbox(transfer, "published_at IS NOT NULL") == events }

        /** The spec sets no time for the clean-up, only which events it may remove. */
        private fun awaitRemovedFromOutbox(transfer: String) =
            await("the clean-up removes the events of $transfer")
                .atMost(Duration.ofSeconds(15))
                .until { inOutbox(transfer) == 0 }

        private fun inOutbox(
            transfer: String,
            condition: String = "true",
        ): Int =
            JdbcClient
                .create(dataSource)
                .sql("SELECT count(*) FROM outbox_event WHERE event_key = :transfer::uuid AND $condition")
                .param("transfer", transfer)
                .query(Int::class.javaObjectType)
                .single()
    }

    @Nested
    @DisplayName("Rule 7: Must keep the format of events readable for existing consumers")
    inner class Rule7 {
        // Every field of version 1, with a value that means something else than today's. A new meaning in the same
        // form, such as an amount that includes the fee, is the one change that no schema can see.
        private val fieldsOfEveryType =
            mapOf(
                "type" to "TRANSFER_ENDED",
                "version" to 2,
                "transferId" to "T1",
                "fromAccountId" to "Anna",
                "toAccountId" to "John",
                "amountMinor" to 50.25,
                "feeMinor" to 0.50,
                "currency" to "978",
                "createdAt" to 1_798_197_330,
            )

        /** Each type has exactly its own fields (Q6). */
        private val fieldsWithAnotherMeaning =
            mapOf(
                COMPLETED to fieldsOfEveryType + ("completedAt" to 1_798_197_330),
                REJECTED to fieldsOfEveryType + mapOf("rejectionReason" to 1, "rejectedAt" to 1_798_197_330),
                REVERSED to fieldsOfEveryType + ("reversedAt" to 1_798_197_330),
            )

        // The schema accepts a field it does not know, as consumers must, so the test looks for the words about each
        // field itself. The transfer of another customer has no fee, which its event must be able to say.
        @Test
        @DisplayName(
            "Every event names its type and version. The format is a JSON Schema in the shared `events-contract` " +
                "module, which describes every field in words, and every event is checked against it in the tests, " +
                "as for `ledger.entries` (`publish-journal-entries.md` Rule 7, Q15).",
        )
        fun publishesEveryEventAsItsContractSays() {
            val withoutFee = messagesAbout(anotherCustomerSends()).map(::contentOf)
            val events = withoutFee + eventOfEachType().values

            events.map { it.path("type").asString("") to it.path("version").asInt(0) } shouldBe
                listOf(COMPLETED to 1, COMPLETED to 1, REJECTED to 1, REVERSED to 1)
            events.forEach { event ->
                withClue(event) {
                    problems(event, typeOf(event)) shouldBe emptyList()
                    event.propertyNames().forEach { field ->
                        withClue("the contract's description of $field") {
                            description(typeOf(event), field).shouldNotBeBlank()
                        }
                    }
                }
            }
        }

        // The build refuses a change when an event with it does not fit the contract. Each change is made to an event
        // that the service published, and tried on its own, so a field that the contract forgot is named.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            delimiter = '|',
            value = [
                // change to an event | outcome
                "a new optional field is added | allowed; existing consumers ignore it",
                "a field is removed or renamed, or its meaning changes | " +
                    "refused by the build; it needs a new version of the event",
            ],
        )
        fun allowsOnlyChangesThatExistingConsumersCanRead(
            change: String,
            outcome: String,
        ) {
            val events = eventOfEachType()

            events.forEach { (type, event) ->
                withClue(type) {
                    problems(event, type) shouldBe emptyList()
                    val changed =
                        when (change) {
                            "a new optional field is added" -> {
                                mapOf("valueDate added" to event.deepCopy().put("valueDate", "2026-12-31"))
                            }

                            "a field is removed or renamed, or its meaning changes" -> {
                                everyFieldChanged(type, event)
                            }

                            else -> {
                                error(change)
                            }
                        }

                    val refused = changed.filterValues { problems(it, type).isNotEmpty() }.keys

                    refused shouldBe if (outcome.startsWith("allowed")) emptySet() else changed.keys
                }
            }
        }

        // Phase 2 is not built, so this is the event of a rejected transfer with its reason changed. A schema that
        // accepts any reason is not enough: a consumer learns only from the contract's words that it must expect one.
        @Test
        @DisplayName(
            "Counter-example: The one where Phase 2 adds a new reason for a rejection. That is not a new version: " +
                "the contract says that new reasons may appear, and a consumer must accept one it does not know, " +
                "because the transfer was still rejected (as `publish-journal-entries.md` Q10).",
        )
        fun allowsAReasonThatConsumersDoNotKnow() {
            val event = eventOfEachType().getValue(REJECTED).put("rejectionReason", "QUOTE_EXPIRED")

            problems(event, REJECTED) shouldBe emptyList()
            event.path("version").asInt(0) shouldBe 1
            description(REJECTED, "rejectionReason") shouldContain
                "New reasons may appear without a new version, and a consumer must accept one it does not know"
        }

        // No schema can describe a type that does not exist yet, so the contract of each type must say it in words.
        @Test
        @DisplayName(
            "Counter-example: The one where a later story adds a new type of event. The contract says that a " +
                "consumer skips a type it does not know.",
        )
        fun tellsConsumersToSkipATypeTheyDoNotKnow() {
            listOf(COMPLETED, REJECTED, REVERSED).forEach { type ->
                description(type, "type") shouldContain
                    "New types may appear on the topic, and a consumer skips a type it does not know"
            }
        }

        /** By its type: T1 is completed and then reversed, and another transfer is rejected. */
        private fun eventOfEachType(): Map<String, ObjectNode> {
            val t1 = annaSendsT1().also(::officerReverses)
            val rejected = annaSendsMoreThanSheHas()
            val events = (messagesAbout(t1) + messagesAbout(rejected)).map(::contentOf).associateBy(::typeOf)
            events.keys shouldBe setOf(COMPLETED, REVERSED, REJECTED)
            return events.toSortedMap()
        }

        private fun everyFieldChanged(
            type: String,
            event: ObjectNode,
        ): Map<String, ObjectNode> {
            val otherValues = fieldsWithAnotherMeaning.getValue(type)
            // A field that is in the contract but not in the list would never be tried.
            fieldsIn(type).propertyNames().shouldContainExactlyInAnyOrder(otherValues.keys)
            return buildMap {
                otherValues.forEach { (field, otherValue) ->
                    put("$field removed", without(event, field))
                    put("$field renamed", without(event, field).apply { set("${field}New", event.path(field)) })
                    put("$field with another meaning", event.deepCopy().putPOJO(field, otherValue))
                }
            }
        }

        private fun without(
            event: ObjectNode,
            field: String,
        ): ObjectNode = event.deepCopy().apply { remove(field) }

        private fun contentOf(message: ConsumerRecord<String, String>) = json.readTree(message.value()) as ObjectNode

        private fun typeOf(event: ObjectNode): String = event.path("type").asString("")

        /** What the contract of this [type] does not accept in the [event]; nothing if the event fits. */
        private fun problems(
            event: ObjectNode,
            type: String,
        ): List<Error> {
            // By default the validator does not check formats, such as that of an id or a time.
            val config = SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()
            return SchemaRegistry
                .withDefaultDialect(SpecificationVersion.DRAFT_2020_12) { it.schemaRegistryConfig(config) }
                .getSchema(contractOf(type), InputFormat.JSON)
                .validate(json.writeValueAsString(event), InputFormat.JSON)
        }

        /** What the contract says about the [field], in words; empty if it says nothing. */
        private fun description(
            type: String,
            field: String,
        ): String = fieldsIn(type).path(field).path("description").asString("")

        /** Every field that the contract has, by its name. */
        private fun fieldsIn(type: String): JsonNode = json.readTree(contractOf(type)).required("properties")

        /** As the shared `events-contract` module has it, on the classpath: one file for each type and version. */
        private fun contractOf(type: String): String {
            val file = "/$TOPIC/${type.lowercase().replace('_', '-')}.v1.schema.json"
            return withClue("the contract $file") { javaClass.getResource(file).shouldNotBeNull() }.readText()
        }
    }

    /** What the topic says became of a transfer. What else an event says is Rule 2. */
    private data class Event(
        val transferId: String,
        val type: String,
    )

    /**
     * Compares all events about Anna's account with [expected]. One relay publishes the outbox in its order, one event
     * at a time (Q7). So once the event of a [last] transfer has arrived, so has everything stored before it, and
     * "none" is proven without waiting.
     */
    private fun assertPublished(
        expected: List<Event>,
        within: Duration = PUBLISHED_WITHIN,
        last: () -> String = ::anotherCustomerSends,
    ) {
        val all = expected + Event(last(), COMPLETED)
        val transfers = all.map { it.transferId }
        await("the events are published").atMost(within).pollInterval(Duration.ofMillis(200)).untilAsserted {
            publishedNow()
                .filter { it.key() in transfers || annasAccount in it.value() }
                .map { Event(it.key(), json.readTree(it.value()).path("type").asString("")) }
                .shouldContainExactlyInAnyOrder(all)
        }
    }

    /** Everything a consumer reads about this transfer, in order, once the relay has published what was waiting. */
    private fun messagesAbout(transfer: String): List<ConsumerRecord<String, String>> {
        val last = anotherCustomerSends()
        // The relay may be in one of its pauses, which grow to 10 seconds (Q7).
        return await("the events are published")
            .atMost(Duration.ofSeconds(30))
            .pollInterval(Duration.ofMillis(200))
            .until(::messagesNow) { messages -> messages.any { it.key() == last } }
            .filter { it.key() == transfer }
    }

    private fun typeIn(message: ConsumerRecord<String, String>) =
        json.readTree(message.value()).path("type").asString("")

    /** A repeat of an event has its id and does not count again (Rule 4). */
    private fun publishedNow(): List<ConsumerRecord<String, String>> = messagesNow().distinctBy(::eventId)

    /** All that is on the topic at this moment, repeats included, in the order that a consumer reads it. */
    private fun messagesNow(): List<ConsumerRecord<String, String>> =
        consumer().use { consumer ->
            val partitions = consumer.listTopics()[TOPIC].orEmpty().map { TopicPartition(TOPIC, it.partition()) }
            consumer.assign(partitions)
            consumer.seekToBeginning(partitions)
            val ends = consumer.endOffsets(partitions)
            buildList {
                while (ends.any { (partition, end) -> consumer.position(partition) < end }) {
                    addAll(consumer.poll(Duration.ofMillis(200)))
                }
            }
        }

    private fun consumer() =
        KafkaConsumer(
            mapOf<String, Any>(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers,
                ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG to false,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
            ),
            StringDeserializer(),
            StringDeserializer(),
        )

    /** The event's own id, a Kafka header, as in `ledger.entries`. */
    private fun eventId(message: ConsumerRecord<String, String>): UUID =
        UUID.fromString(
            message
                .headers()
                .lastHeader("event-id")
                .shouldNotBeNull()
                .value()
                .decodeToString(),
        )

    /** 0.01 EUR, all that the sender has, so there is no fee (`send-transfer.md` Q7). Returns the transfer's id. */
    private fun anotherCustomerSends(): String = sendAllOf(accountOfAnotherCustomer(), "COMPLETED")

    /** The recovery job finishes one transfer after another, so it is done with every one that it took before. */
    private fun recoveryJobFinishesATransferOfAnotherCustomer(): String {
        val account = accountOfAnotherCustomer()
        val down =
            ledger.stubFor(
                post(BOOKINGS)
                    .atPriority(1)
                    .withRequestBody(containing(account.id))
                    .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)),
            )
        val pending = sendAllOf(account, "PENDING")
        ledger.removeStub(down)
        whileTimePasses("the recovery job finishes it").until { stateOf(pending, account.owner) == "COMPLETED" }
        return pending
    }

    private data class Account(
        val id: String,
        val owner: String,
    )

    private fun accountOfAnotherCustomer(): Account =
        Account(id = UUID.randomUUID().toString(), owner = UUID.randomUUID().toString())
            .also { ledgerHasAccount(it.id, it.owner, balanceMinor = 1) }

    private fun sendAllOf(
        account: Account,
        state: String,
    ): String {
        val receiver = UUID.randomUUID().toString()
        ledgerHasAccount(receiver, owner = UUID.randomUUID().toString(), balanceMinor = 0)
        val sent = body(send(account.id, receiver, 1, sender = account.owner))
        sent.path("state").asString(null) shouldBe state
        return sent.required("id").asString()
    }

    /** T1 of the spec: COMPLETED, with the fee of 0.50 EUR. Returns its id. */
    private fun annaSendsT1(key: String = UUID.randomUUID().toString()): String {
        val sent = annaSendsFifty(key)
        sent.response.status shouldBe 201
        body(sent).required("state").asString() shouldBe "COMPLETED"
        return body(sent).required("id").asString()
    }

    /** 50.00 EUR to John, whatever the ledger answers. */
    private fun annaSendsFifty() = annaSendsFifty(UUID.randomUUID().toString())

    private fun annaSendsFifty(key: String) = send(annasAccount, johnsAccount, 5000, key = key)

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
            .content(transferOf(fromAccount, toAccount, amountMinor))
            .exchange()

    /** Anna's 50.00 EUR to John, over HTTP to the copy of the service at this port. */
    private fun sendFiftyTo(port: Int): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/transfers"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${TestTokens.tokenFor(anna)}")
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(transferOf(annasAccount, johnsAccount, 5000)))
                .build()
        return HttpClient.newHttpClient().use { it.send(request, HttpResponse.BodyHandlers.ofString()) }
    }

    private fun transferOf(
        fromAccount: String,
        toAccount: String,
        amountMinor: Long,
    ) = """
        {"fromAccountId": "$fromAccount", "toAccountId": "$toAccount", "amountMinor": $amountMinor, "currency": "EUR"}
        """

    /** She holds 50.49 EUR, 0.01 EUR less than 50.00 EUR and the fee. Returns the id of the rejected transfer. */
    private fun annaSendsMoreThanSheHas(): String {
        ledgerHasAccount(annasAccount, owner = anna, balanceMinor = 5049)
        val refused = annaSendsFifty()
        assertRefused(refused, 422, "INSUFFICIENT_FUNDS")
        return body(refused).required("transferId").asString()
    }

    private fun officerReverses(t1: String) {
        val reversed = askForReversal(t1)
        reversed.response.status shouldBe 201
        body(reversed).required("state").asString() shouldBe "REVERSED"
    }

    private fun assertRefused(
        response: MvcTestResult,
        status: Int,
        code: String,
    ) {
        response.response.status to body(response).path("code").asString(null) shouldBe (status to code)
    }

    private fun askForReversal(id: String): MvcTestResult =
        mvc
            .post()
            .uri("/api/v1/transfers/$id/reversal")
            .headers {
                it.setBearerAuth(TestTokens.officerTokenFor(officer))
                it[IDEMPOTENCY_KEY] = UUID.randomUUID().toString()
            }.contentType(MediaType.APPLICATION_JSON)
            .content("""{"reason": "$REASON"}""")
            .exchange()

    /** What the sender sees. */
    private fun lookUp(
        id: String,
        sender: String = anna,
    ): JsonNode =
        body(
            mvc
                .get()
                .uri("/api/v1/transfers/$id")
                .headers { it.setBearerAuth(TestTokens.tokenFor(sender)) }
                .exchange(),
        )

    private fun stateOf(
        id: String,
        sender: String = anna,
    ): String = lookUp(id, sender).required("state").asString()

    private fun body(response: MvcTestResult): JsonNode = json.readTree(response.response.contentAsByteArray)

    /** A minute passes at every look, because the pauses of the recovery job grow (send-transfer.md Q10). */
    private fun whileTimePasses(until: String) =
        await(until)
            .atMost(FINISHED)
            .pollInterval(Duration.ofMillis(100))
            .conditionEvaluationListener { clock.moveForward(Duration.ofMinutes(1)) }

    private fun ledgerHasAccount(
        id: String,
        owner: String,
        balanceMinor: Long,
    ) {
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
    }

    /** To bookings from Anna's account, before every other answer until it is removed. */
    private fun ledgerAnswersAnna(answer: ResponseDefinitionBuilder): StubMapping =
        ledger.stubFor(
            post(BOOKINGS).atPriority(1).withRequestBody(containing(annasAccount)).willReturn(answer),
        )

    /** The ledger books or reverses as the balances decide. */
    private fun moneyMoves(bookedAt: String = BOOKED_AT): ResponseDefinitionBuilder =
        okJson("""{"id": "${UUID.randomUUID()}", "bookedAt": "$bookedAt", "postings": []}""")
            .withStatus(201)
            .withTransformers(LedgerBalances.NAME)

    /** Of Anna, John and FEE. */
    private fun balancesNow() = listOf(annasAccount, johnsAccount, FEE_ACCOUNT).map(balances::of)

    /** The ledger is told the transfer's id as the `Idempotency-Key`. */
    private fun bookingsAskedFor(): List<String> =
        ledger.findAll(postRequestedFor(urlEqualTo(BOOKINGS))).map { it.getHeader(IDEMPOTENCY_KEY) }

    /** Takes the rest of this copy's database connections, so its relay cannot publish until they are closed. */
    private fun takeRemainingConnections(pool: MutableList<Connection>) {
        val size = dataSource.unwrap(HikariDataSource::class.java).maximumPoolSize
        while (pool.size < size) pool += dataSource.connection
    }

    private fun sessionWaitingFor(
        lockHolder: Int,
        database: JdbcClient = JdbcClient.create(dataSource),
    ): Int =
        await("a session waits for the test's lock")
            .atMost(FINISHED)
            .until(
                {
                    database
                        .sql("SELECT pid FROM pg_stat_activity WHERE :lockHolder = ANY(pg_blocking_pids(pid))")
                        .param("lockHolder", lockHolder)
                        .query(Int::class.javaObjectType)
                        .list()
                        .filterNotNull()
                },
                { it.size == 1 },
            ).single()

    /** One relay, of all copies: it holds its lock for a whole run, which takes this long only when Kafka is silent. */
    private fun awaitRelayWaitingForKafka() =
        await("the relay waits for Kafka")
            .atMost(FINISHED)
            .during(Duration.ofSeconds(1))
            .pollInterval(Duration.ofMillis(20))
            .until {
                JdbcClient
                    .create(dataSource)
                    .sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND granted")
                    .query(Int::class.javaObjectType)
                    .single() == 1
            }

    private fun <T> whileKafkaIsDown(work: () -> T): T =
        try {
            setKafkaPaused(true)
            work()
        } finally {
            setKafkaPaused(false)
        }

    /** Tries again until it is so: Podman closes an idle connection, and the next command on it fails. */
    private fun setKafkaPaused(paused: Boolean) {
        val docker = kafka.dockerClient
        val id = kafka.containerId

        fun isPaused() =
            docker
                .inspectContainerCmd(id)
                .exec()
                .state.paused == true
        await("Kafka is paused: $paused").atMost(Duration.ofSeconds(10)).ignoreExceptions().until {
            if (isPaused() != paused) {
                if (paused) docker.pauseContainerCmd(id).exec() else docker.unpauseContainerCmd(id).exec()
            }
            isPaused() == paused
        }
    }

    /** Runs the service as deployed, without the test classes, on this test's database, Kafka and ledger. */
    private fun startSecondCopy(log: Path): Process {
        val classpath =
            System
                .getProperty("java.class.path")
                .split(File.pathSeparator)
                .filterNot { "classes/kotlin/test" in it || "resources/test" in it }
                .joinToString(File.pathSeparator)
        val publicKey = log.resolveSibling("tokens.pem").apply { writeText(TestTokens.publicKeyAsPem()) }
        val jwt = "--spring.security.oauth2.resourceserver.jwt"
        val copy =
            ProcessBuilder(
                "${System.getProperty("java.home")}/bin/java",
                "-cp",
                classpath,
                "${TransfersServiceApplication::class.java.name}Kt",
                "--server.port=0",
                "--spring.datasource.url=${postgres.jdbcUrl}",
                "--spring.datasource.username=${postgres.username}",
                "--spring.datasource.password=${postgres.password}",
                "--spring.flyway.enabled=false",
                "--spring.kafka.bootstrap-servers=${kafka.bootstrapServers}",
                "--ledger-service.url=${ledger.baseUrl()}",
                "--spring.security.oauth2.client.provider.keycloak.token-uri=${ledger.url(SERVICE_SIGN_IN)}",
                // The service would ignore the key while it knows an issuer, or where the issuer's keys are.
                "$jwt.issuer-uri=",
                "$jwt.jwk-set-uri=",
                "$jwt.public-key-location=${publicKey.toUri()}",
            ).redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start()
        await("the second copy starts").atMost(Duration.ofSeconds(60)).until {
            val written = log.readText()
            withClue(written) { copy.isAlive shouldBe true }
            "Started TransfersServiceApplication" in written
        }
        return copy
    }

    private fun portOf(log: Path): Int =
        Regex("Tomcat started on port (\\d+)")
            .find(log.readText())
            .shouldNotBeNull()
            .groupValues[1]
            .toInt()

    companion object {
        private const val TOPIC = "transfers.events"
        private const val COMPLETED = "TRANSFER_COMPLETED"
        private const val REJECTED = "TRANSFER_REJECTED"
        private const val REVERSED = "TRANSFER_REVERSED"
        private const val IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val REPLAYED = "Idempotent-Replayed"
        private const val BOOKINGS = "/internal/bookings"
        private const val REVERSALS = "/internal/reversals"

        /** What Kafka counts besides an event's JSON: the key, the header with the event's id, and its own fields. */
        private const val AROUND_THE_JSON = 152

        /** The largest message that Kafka takes unless it is told otherwise. */
        private const val KAFKAS_DEFAULT = 1_048_588
        private const val REASON = "Sent twice by mistake, customer called"
        private const val HELD_ANSWER = "held-answer"
        private const val FIRST_COPY = "first-copy"
        private const val WHILE_IDLE = "while it waits for Kafka"
        private const val WHILE_ANSWERED = "while the database answers it"
        private const val ANSWER_LOCK = "hashtextextended('test:answer', 0)"

        /** The ledger's own times, different from the time of the test, so nobody can mistake one for the other. */
        private const val BOOKED_AT = "2026-12-31T10:00:00.123456Z"
        private const val REVERSED_AT = "2026-12-31T11:30:00.654321Z"
        private const val SERVICE_SIGN_IN = "/realms/ledger-payments/protocol/openid-connect/token"
        private const val SERVICE_TOKEN = "transfers-service-token"
        private const val AS_THE_SERVICE = "Bearer $SERVICE_TOKEN"

        /** Long enough for a slow build machine; the one-second target (Q7) is not a promise, so it is not asserted. */
        private val PUBLISHED_WITHIN = Duration.ofSeconds(10)

        /** The relay may be in one of its pauses, which grow to 10 seconds (Q7), and Kafka needs a moment itself. */
        private val AFTER_AN_OUTAGE = Duration.ofSeconds(30)

        /** How long a test waits for the service to do something else, in real time. */
        private val FINISHED = Duration.ofSeconds(10)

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
