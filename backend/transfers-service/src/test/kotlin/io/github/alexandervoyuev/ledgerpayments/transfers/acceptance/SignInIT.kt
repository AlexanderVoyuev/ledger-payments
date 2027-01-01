package io.github.alexandervoyuev.ledgerpayments.transfers.acceptance

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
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
import io.github.alexandervoyuev.ledgerpayments.transfers.KafkaTestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.KeycloakTestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.KeycloakTestcontainersConfiguration.KeycloakContainer
import io.github.alexandervoyuev.ledgerpayments.transfers.TestClock
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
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
import org.springframework.web.util.HtmlUtils
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.UUID

/**
 * Acceptance tests for the examples of `docs/specs/sign-in.md` about sending money. Customers register on the pages of
 * a real identity provider, as in a browser, and the service signs in there as itself. WireMock stands in for
 * `ledger-service`.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(
    TestcontainersConfiguration::class,
    KafkaTestcontainersConfiguration::class,
    KeycloakTestcontainersConfiguration::class,
    TestClock::class,
)
class SignInIT(
    @Autowired private val mvc: MockMvcTester,
    @Autowired private val json: JsonMapper,
    @Autowired private val clock: TestClock.MovableClock,
    @Autowired private val keycloak: KeycloakContainer,
) {
    /**
     * The service renews its sign-in a minute before it ends. One that lasts a minute is therefore renewed for every
     * request to the ledger, and a test need not wait 4 minutes until the service must renew it.
     */
    @BeforeEach
    fun startAnew() {
        keycloak.limitTokensOf("transfers-service", validFor = Duration.ofMinutes(1))
        ledger.resetAll()
        ledger.stubFor(
            get(urlPathEqualTo("/internal/accounts"))
                .withQueryParam("kind", equalTo("FEE"))
                .withQueryParam("currency", equalTo("EUR"))
                .willReturn(okJson("""{"items": [{"id": "$FEE_ACCOUNT"}]}""")),
        )
        ledger.stubFor(
            post(BOOKINGS).willReturn(
                okJson("""{"id": "${UUID.randomUUID()}", "bookedAt": "2026-12-30T09:00:00Z", "postings": []}""")
                    .withStatus(201),
            ),
        )
    }

    /** The rest of this rule is tested in `ledger-service` and `api-gateway`. */
    @Nested
    @DisplayName("Rule 6: Must end a sign-in after a limited time")
    inner class Rule6 {
        @Test
        @DisplayName(
            "Counter-example: The one where Anna sends 50.00 EUR, the transfer is PENDING, and she signs out. It is " +
                "finished all the same: Anna −50.50, John +50.00, FEE +0.50",
        )
        fun finishesAPendingTransferAfterAnnaSignsOut() {
            val anna = register()
            val annasAccount = ledgerHasAccount(anna.customerId)
            val johnsAccount = ledgerHasAccount(owner = UUID.randomUUID().toString())
            val outage =
                ledger.stubFor(
                    post(BOOKINGS).atPriority(1).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)),
                )
            val pending = sendFifty(anna, annasAccount, johnsAccount)
            assertAnswered(pending, 202, "PENDING")

            signOut(anna)
            ledger.removeStub(outage)

            // Her copied token still works for up to 5 minutes, which shows her transfer without a new sign-in.
            assertIsCompletedByTheRecoveryJob(anna, pending)
            assertBookedOnce(pending, annasAccount, johnsAccount)
        }

        private fun signOut(anna: SignedIn) {
            val page =
                anna.browser.open(
                    UriComponentsBuilder
                        .fromUriString("${keycloak.realmUrl()}/protocol/openid-connect/logout")
                        .queryParam("id_token_hint", anna.tokens.required("id_token").asString())
                        .build(true)
                        .toUri(),
                )
            page.body() shouldContain "You are logged out"
            val renewed =
                askForTokens(
                    "grant_type" to "refresh_token",
                    "client_id" to WEB_UI,
                    "refresh_token" to anna.tokens.required("refresh_token").asString(),
                )
            renewed.statusCode() shouldBe 400
            json.readTree(renewed.body()).path("error").asString() shouldBe "invalid_grant"
        }
    }

    /** The rest of this rule is tested in `ledger-service` and `api-gateway`. */
    @Nested
    @DisplayName("Rule 7: Must keep working for signed-in customers while the identity provider is down")
    inner class Rule7 {
        private lateinit var anna: SignedIn
        private lateinit var annasAccount: String
        private lateinit var johnsAccount: String

        /**
         * Anna has sent money before. So the service knows the keys that her token is checked with, and the FEE
         * account, for which it asks the ledger only once.
         */
        @BeforeEach
        fun annaHasSentBefore() {
            anna = register()
            annasAccount = ledgerHasAccount(anna.customerId)
            johnsAccount = ledgerHasAccount(owner = UUID.randomUUID().toString())
            assertAnswered(sendFifty(anna, annasAccount, johnsAccount), 201, "COMPLETED")
            ledger.resetRequests()
        }

        @AfterEach
        fun bringTheIdentityProviderBack() {
            whenAccountsAreChecked = {}
            keycloak.comeBack()
        }

        @Test
        @DisplayName(
            "The one where Anna sends 50.00 EUR, her accounts are checked, and then `transfers-service` cannot renew " +
                "its own sign-in to ask for the booking. The transfer is PENDING, not REJECTED. When the identity " +
                "provider is back, the recovery job books it once: Anna −50.50, John +50.00, FEE +0.50",
        )
        fun booksOnceTheServiceCanSignInAgain() {
            // John's account is the last thing that the service checks.
            whenAccountsAreChecked = { if (it == johnsAccount) keycloak.goDown() }

            val pending = sendFifty(anna, annasAccount, johnsAccount)

            assertAnswered(pending, 202, "PENDING")
            timesAskedFor(annasAccount) shouldBe 1
            timesAskedFor(johnsAccount) shouldBe 1
            bookingsAskedFor() shouldBe emptyList()

            keycloak.comeBack()
            assertIsCompletedByTheRecoveryJob(anna, pending)
            assertBookedOnce(pending, annasAccount, johnsAccount)
        }

        @Test
        @DisplayName(
            "The one where Anna sends 50.00 EUR while `transfers-service` cannot renew its own sign-in, so it cannot " +
                "check the accounts either. She is told to try again later, and no transfer is created",
        )
        fun createsNoTransferWhileTheServiceCannotSignIn() {
            val key = UUID.randomUUID().toString()
            keycloak.goDown()

            val refused = sendFifty(anna, annasAccount, johnsAccount, key)

            refused.response.status shouldBe 503
            body(refused).path("code").asString(null) shouldBe "TEMPORARILY_UNAVAILABLE"
            body(refused).has("transferId") shouldBe false
            // The same code would mean that Anna's own token cannot be checked (Q10), but she is still served.
            lookUp(anna, UUID.randomUUID().toString()).response.status shouldBe 404
            timesAskedFor(annasAccount) shouldBe 0

            keycloak.comeBack()
            // Her key was not used up, so this is a new transfer and not a repeat.
            val sent = sendFifty(anna, annasAccount, johnsAccount, key)
            assertAnswered(sent, 201, "COMPLETED")
            sent.response.getHeader("Idempotent-Replayed") shouldBe null
            assertBookedOnce(sent, annasAccount, johnsAccount)
        }

        private fun timesAskedFor(account: String): Int =
            ledger.findAll(getRequestedFor(urlEqualTo("$CUSTOMER_ACCOUNTS/$account"))).size
    }

    private fun assertAnswered(
        response: MvcTestResult,
        status: Int,
        state: String,
    ) {
        response.response.status to body(response).path("state").asString(null) shouldBe (status to state)
    }

    /** A minute passes at every look, because the pauses of the recovery job grow (send-transfer.md Q10). */
    private fun assertIsCompletedByTheRecoveryJob(
        anna: SignedIn,
        pending: MvcTestResult,
    ) {
        await("the recovery job completes the transfer")
            .atMost(Duration.ofSeconds(10))
            .pollInterval(Duration.ofMillis(100))
            .conditionEvaluationListener { clock.moveForward(Duration.ofMinutes(1)) }
            .untilAsserted { assertAnswered(lookUp(anna, idOf(pending)), 200, "COMPLETED") }
    }

    /** The ledger made one booking, asked for by the service itself and never with Anna's token. */
    private fun assertBookedOnce(
        transfer: MvcTestResult,
        annasAccount: String,
        johnsAccount: String,
    ) {
        val booked = ledger.allServeEvents.filter { it.request.url == BOOKINGS && it.response.status == 201 }
        booked.map { it.request.getHeader(IDEMPOTENCY_KEY) } shouldBe listOf(idOf(transfer))
        bookingsAskedFor().toSet() shouldBe setOf(idOf(transfer))
        val request = booked.single().request
        json.readTree(request.body).required("postings").values().map {
            Triple(
                it.required("accountId").asString(),
                it.required("amountMinor").longValue(),
                it.required("currency").asString(),
            )
        } shouldBe
            listOf(
                Triple(annasAccount, -5050L, "EUR"),
                Triple(johnsAccount, 5000L, "EUR"),
                Triple(FEE_ACCOUNT, 50L, "EUR"),
            )
        subjectOf(request.getHeader(HttpHeaders.AUTHORIZATION).removePrefix("Bearer ")) shouldBe "transfers-service"
    }

    /** The `Idempotency-Key` of every booking the ledger was asked for, whether it answered or not. */
    private fun bookingsAskedFor(): List<String> =
        ledger.findAll(postRequestedFor(urlEqualTo(BOOKINGS))).map { it.getHeader(IDEMPOTENCY_KEY) }

    private fun ledgerHasAccount(owner: String): String {
        val id = UUID.randomUUID().toString()
        ledger.stubFor(
            get("$CUSTOMER_ACCOUNTS/$id").willReturn(
                okJson(
                    """
                    {"id": "$id", "ownerId": "$owner", "currency": "EUR", "status": "OPEN",
                     "availableBalanceMinor": 20000}
                    """,
                ).withTransformers(ACCOUNT_CHECK),
            ),
        )
        return id
    }

    private fun sendFifty(
        anna: SignedIn,
        fromAccount: String,
        toAccount: String,
        key: String = UUID.randomUUID().toString(),
    ): MvcTestResult =
        mvc
            .post()
            .uri("/api/v1/transfers")
            .headers {
                it.setBearerAuth(anna.token)
                it[IDEMPOTENCY_KEY] = key
            }.contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {"fromAccountId": "$fromAccount", "toAccountId": "$toAccount", "amountMinor": 5000, "currency": "EUR"}
                """,
            ).exchange()

    private fun lookUp(
        anna: SignedIn,
        id: String,
    ): MvcTestResult =
        mvc
            .get()
            .uri("/api/v1/transfers/$id")
            .headers { it.setBearerAuth(anna.token) }
            .exchange()

    private fun idOf(response: MvcTestResult): String = body(response).required("id").asString()

    private fun body(response: MvcTestResult): JsonNode = json.readTree(response.response.contentAsByteArray)

    private fun subjectOf(token: String): String =
        json.readTree(Base64.getUrlDecoder().decode(token.split(".")[1])).required("sub").asString()

    /** A new customer registers on the identity provider's own page, which also signs them in. */
    private fun register(): SignedIn {
        val browser = Browser()
        val form =
            browser.open(
                UriComponentsBuilder
                    .fromUriString("${keycloak.realmUrl()}/protocol/openid-connect/auth")
                    .queryParam("client_id", WEB_UI)
                    .queryParam("response_type", "code")
                    .queryParam("redirect_uri", WEB_UI_ADDRESS)
                    .queryParam("scope", "openid")
                    .queryParam("prompt", "create")
                    .queryParam("code_challenge_method", "S256")
                    .queryParam("code_challenge", sha256(CODE_VERIFIER))
                    .encode()
                    .build()
                    .toUri(),
            )
        val registered =
            browser.submit(
                form,
                "email" to "anna-${UUID.randomUUID()}@example.com",
                "password" to PASSWORD,
                "password-confirm" to PASSWORD,
            )
        val back = registered.headers().firstValue(HttpHeaders.LOCATION).orElse(registered.body())
        back shouldStartWith WEB_UI_ADDRESS
        val code =
            UriComponentsBuilder
                .fromUriString(back)
                .build()
                .queryParams
                .getFirst("code")
        val tokens =
            askForTokens(
                "grant_type" to "authorization_code",
                "client_id" to WEB_UI,
                "redirect_uri" to WEB_UI_ADDRESS,
                "code" to checkNotNull(code) { "No code in $back" },
                "code_verifier" to CODE_VERIFIER,
            )
        check(tokens.statusCode() == 200) { tokens.body() }
        return SignedIn(browser, json.readTree(tokens.body()))
    }

    private fun askForTokens(vararg fields: Pair<String, String>): HttpResponse<String> =
        sendForm(URI.create("${keycloak.realmUrl()}/protocol/openid-connect/token"), fields.toMap())

    private fun sha256(text: String): String =
        Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    /** A browser that is signed in, and what the UI in it got from the identity provider. */
    private inner class SignedIn(
        val browser: Browser,
        val tokens: JsonNode,
    ) {
        val token: String = tokens.required("access_token").asString()
        val customerId: String = subjectOf(token)
    }

    companion object {
        private const val IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val BOOKINGS = "/internal/bookings"
        private const val CUSTOMER_ACCOUNTS = "/internal/customer-accounts"
        private const val ACCOUNT_CHECK = "account-check"
        private const val PASSWORD = "correct-horse-battery-1"

        /** The bank's UI, as the identity provider knows it, and the address where it returns a customer. */
        private const val WEB_UI = "web-ui"
        private const val WEB_UI_ADDRESS = "http://localhost:5173/"

        /** One verifier for all sign-ins is enough here: it protects a real browser's code from other apps (PKCE). */
        private const val CODE_VERIFIER = "a-code-verifier-of-at-least-forty-three-characters"

        /** The same in every test, because the service asks for it only once. */
        private val FEE_ACCOUNT = UUID.randomUUID().toString()

        /** What happens when the ledger is asked for this customer's account, before it answers. */
        @Volatile
        private var whenAccountsAreChecked: (account: String) -> Unit = {}

        private val accountCheck =
            object : ResponseDefinitionTransformerV2 {
                override fun getName() = ACCOUNT_CHECK

                override fun applyGlobally() = false

                override fun transform(serveEvent: ServeEvent): ResponseDefinition {
                    whenAccountsAreChecked(serveEvent.request.url.substringAfterLast('/'))
                    return serveEvent.responseDefinition
                }
            }

        private val ledger =
            WireMockServer(options().bindAddress("127.0.0.1").dynamicPort().extensions(accountCheck)).apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun addresses(registry: DynamicPropertyRegistry) {
            registry.add("ledger-service.url") { ledger.baseUrl() }
        }
    }
}

/**
 * Keeps cookies and follows no redirects. The JDK's own cookie store would not send the identity provider's secure
 * cookies back over plain HTTP, as browsers do on localhost.
 */
private class Browser {
    private val cookies = mutableMapOf<String, String>()

    fun open(address: URI): HttpResponse<String> = keepingCookies { send(request(address).GET()) }

    /** The password goes where the form says. */
    fun submit(
        page: HttpResponse<String>,
        vararg fields: Pair<String, String>,
    ): HttpResponse<String> {
        val action = checkNotNull(FORM_ACTION.find(page.body())) { "No form on: ${page.body()}" }.groupValues[1]
        val address = URI.create(HtmlUtils.htmlUnescape(action))
        return keepingCookies { sendForm(address, fields.toMap(), request(address)) }
    }

    private fun request(address: URI): HttpRequest.Builder =
        HttpRequest.newBuilder(address).apply {
            if (cookies.isNotEmpty()) {
                header(HttpHeaders.COOKIE, cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }

    private fun keepingCookies(ask: () -> HttpResponse<String>): HttpResponse<String> =
        ask().also { response ->
            response.headers().allValues(HttpHeaders.SET_COOKIE).forEach {
                val (name, value) = it.substringBefore(';').split("=", limit = 2)
                cookies[name] = value
            }
        }

    private companion object {
        val FORM_ACTION = Regex("""<form[^>]*\saction="([^"]+)"""")
    }
}

private fun sendForm(
    address: URI,
    fields: Map<String, String>,
    request: HttpRequest.Builder = HttpRequest.newBuilder(address),
): HttpResponse<String> {
    val form = fields.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }
    return send(
        request
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
            .POST(HttpRequest.BodyPublishers.ofString(form)),
    )
}

private fun send(request: HttpRequest.Builder): HttpResponse<String> =
    HttpClient.newHttpClient().use { it.send(request.build(), HttpResponse.BodyHandlers.ofString()) }
