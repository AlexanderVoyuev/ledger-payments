package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jose.jwk.source.JWKSetCacheRefreshEvaluator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.Date
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class IdentityProviderKeysClientTest {
    private val identityProvider: HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newVirtualThreadPerTaskExecutor()
            start()
        }

    private val address = "http://localhost:${identityProvider.address.port}/certs"

    @AfterEach
    fun stop() = identityProvider.stop(0)

    /**
     * Spring asks for the keys again every 5 minutes. Anna's token may be younger than that, and she is served as usual
     * (sign-in.md Rule 7).
     */
    @Test
    fun goesOnWithTheLastKeysWhileTheIdentityProviderIsDown() {
        val annasKey = keysWith(newKey("the-key-of-annas-token"))
        answers(annasKey)
        val client = IdentityProviderKeysClient(SimpleClientHttpRequestFactory(), address)
        askForKeys(client)

        identityProvider.stop(0)

        askForKeys(client) shouldBe annasKey
    }

    /**
     * The identity provider changed its key and went down before we saw the new one. Nobody knows whether the token is
     * good, so it is not refused as a bad one, which would be a `BadJwtException` and a 401 (sign-in.md Q10).
     */
    @Test
    fun cannotCheckATokenSignedWithAKeyItHasNotSeenWhileTheIdentityProviderIsDown() {
        val oldKey = newKey("old")
        answers(keysWith(oldKey))
        val decoder = decoderAsTheServiceSetsItUp()
        decoder.decode(annasTokenSignedWith(oldKey)).subject shouldBe "anna"

        identityProvider.stop(0)

        shouldThrowExactly<JwtException> { decoder.decode(annasTokenSignedWith(newKey("new"))) }
            .message shouldContain "its last keys do not include this one"
    }

    /**
     * A proxy may answer for an identity provider that is down, and with 200. An answer with no key that can be used is
     * no better (sign-in.md Q18).
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "<html><body>Back soon</body></html>",
            """{"keys": []}""",
            """{"keys": [{}]}""",
            """{"keys": [{"kty": "a-kind-nobody-knows", "kid": "new"}]}""",
        ],
    )
    fun goesOnWithTheLastKeysWhenTheAnswerHasNoKeyThatCanBeUsed(answer: String) {
        val annasKey = keysWith(newKey("the-key-of-annas-token"))
        answers(annasKey)
        val client = IdentityProviderKeysClient(SimpleClientHttpRequestFactory(), address)
        askForKeys(client)

        identityProvider.removeContext("/certs")
        answers(answer)

        askForKeys(client) shouldBe annasKey
    }

    /**
     * Right after a start there are no last keys. If everyone who waits asks in turn, the waits add up to more than the
     * gateway's 2 seconds for a service, and Anna is not told to try again later (sign-in.md Rule 7, Q10).
     */
    @Test
    fun asksOnceForEveryoneWhoWaitsWhenItNeverGotAnyKeys() {
        val asked = neverAnswers()
        val decoder = decoderAsTheServiceSetsItUp()
        val token = annasTokenSignedWith(newKey("a-key"))

        Executors.newFixedThreadPool(5).use { customers ->
            customers.invokeAll(Collections.nCopies(5, Callable { decoder.decode(token) })).forEach { answer ->
                shouldThrowExactly<ExecutionException> { answer.get() }
                    .cause
                    .shouldBeInstanceOf<JwtException>()::class shouldBe JwtException::class
            }
        }

        asked.get() shouldBe 1
    }

    /**
     * For a token with an unseen key, when the last keys are older than 5 minutes, the library asks twice in a row. Two
     * waits are more than the gateway's 2 seconds for a service (sign-in.md Rule 7, Q10).
     */
    @Test
    fun waitsOnceWhenItIsAskedTwiceInARowWhileTheIdentityProviderIsDown() {
        val annasKey = keysWith(newKey("the-key-of-annas-token"))
        answers(annasKey)
        val requests = SimpleClientHttpRequestFactory().apply { setReadTimeout(Duration.ofMillis(500)) }
        val client = IdentityProviderKeysClient(requests, address)
        askForKeys(client)

        identityProvider.removeContext("/certs")
        val asked = neverAnswers()

        askForKeys(client) shouldBe annasKey
        askForKeys(client) shouldBe annasKey
        asked.get() shouldBe 1
    }

    private fun askForKeys(client: IdentityProviderKeysClient) =
        client.getJWKSet(JWKSetCacheRefreshEvaluator.forceRefresh(), System.currentTimeMillis(), null).toString()

    private fun decoderAsTheServiceSetsItUp(): JwtDecoder =
        NimbusJwtDecoder
            .withJwkSetUri(address)
            .also {
                SecurityConfiguration()
                    .shortWaitForKeys(address, Duration.ofMillis(500), Duration.ofSeconds(1))
                    .customize(it)
            }.build()

    private fun answers(text: String) {
        identityProvider.createContext(
            "/certs",
            HttpHandler { exchange ->
                val body = text.toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body)
                exchange.close()
            },
        )
    }

    /** Like a paused one, it takes the request and never answers. Counts how often it was asked. */
    private fun neverAnswers(): AtomicInteger {
        val asked = AtomicInteger()
        identityProvider.createContext("/certs", HttpHandler { asked.incrementAndGet() })
        return asked
    }

    private fun newKey(id: String): RSAKey = RSAKeyGenerator(2048).keyID(id).generate()

    private fun keysWith(key: RSAKey) = JWKSet(key.toPublicJWK()).toString()

    private fun annasTokenSignedWith(key: RSAKey): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .subject("anna")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
            .apply { sign(RSASSASigner(key)) }
            .serialize()
    }
}
