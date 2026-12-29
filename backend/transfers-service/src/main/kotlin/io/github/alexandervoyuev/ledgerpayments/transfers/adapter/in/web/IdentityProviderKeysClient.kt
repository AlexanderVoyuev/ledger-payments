package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import com.nimbusds.jose.RemoteKeySourceException
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.source.JWKSetCacheRefreshEvaluator
import com.nimbusds.jose.jwk.source.JWKSetSource
import com.nimbusds.jose.proc.JWSKeySelector
import com.nimbusds.jose.proc.SecurityContext
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.net.URI
import java.text.ParseException
import java.time.Duration

/**
 * Asks the identity provider for its keys, and goes on with the last ones while it is down. The cache in front forgets
 * them after 5 minutes, but Anna's token may still be valid then (sign-in.md Rule 7). There is no time limit: after a
 * quiet hour the last keys are an hour old, and her token is not.
 */
internal class IdentityProviderKeysClient(
    requests: ClientHttpRequestFactory,
    private val address: String,
) : JWKSetSource<SecurityContext> {
    private val client = RestClient.builder().requestFactory(requests).build()

    @Volatile
    private var lastKeys: JWKSet? = null

    /** By [System.nanoTime], which does not jump when the clock is set. */
    @Volatile
    private var failedAt = System.nanoTime() - SHARED_FAILURE.toNanos()

    @Volatile
    private var down = false

    override fun getJWKSet(
        refreshEvaluator: JWKSetCacheRefreshEvaluator?,
        currentTime: Long,
        context: SecurityContext?,
    ): JWKSet {
        // Requests wait for the keys in turn, and one with an unseen key may ask twice. If each asked again, the waits
        // would add up.
        if (System.nanoTime() - failedAt < SHARED_FAILURE.toNanos()) {
            return lastKeysOr(RestClientException("The identity provider gave no keys a moment ago"))
        }
        return try {
            askForKeys().also {
                lastKeys = it
                down = false
            }
        } catch (ex: RestClientException) {
            failedAt = System.nanoTime()
            down = true
            lastKeysOr(ex).also {
                log.warn("The identity provider gives no keys, so its last ones stay in use: {}", ex.message)
            }
        }
    }

    private fun lastKeysOr(failure: RestClientException): JWKSet =
        lastKeys ?: throw RemoteKeySourceException(failure.message, failure)

    /**
     * A proxy may answer for an identity provider that is down, with a page of its own and 200. A list without a key
     * that can be used is no better, and must not replace the last keys (sign-in.md Q18).
     */
    private fun askForKeys(): JWKSet {
        val answer =
            client
                .get()
                .uri(URI.create(address))
                .accept(MediaType.APPLICATION_JSON, MediaType("application", "jwk-set+json"))
                .retrieve()
                .body(String::class.java)
        val keys =
            try {
                JWKSet.parse(answer.orEmpty())
            } catch (ex: ParseException) {
                throw RestClientException("The answer contains no keys", ex)
            }
        if (keys.isEmpty) throw RestClientException("The answer contains no keys")
        return keys
    }

    /** Nothing to close: the requests keep no connections of their own. */
    override fun close() = Unit

    /**
     * A token signed with a key that is not among the last ones may be good: the identity provider may have changed its
     * key just before it went down. So it cannot be checked, which is not the same as a bad token (sign-in.md Q10).
     */
    fun refusingToGuessWhileDown(selector: JWSKeySelector<SecurityContext>) =
        JWSKeySelector<SecurityContext> { header, context ->
            selector.selectJWSKeys(header, context).also { keys ->
                if (keys.isEmpty() && down) {
                    throw RemoteKeySourceException(
                        "The identity provider is down, and its last keys do not include this one",
                        null,
                    )
                }
            }
        }

    private companion object {
        val log = LoggerFactory.getLogger(IdentityProviderKeysClient::class.java)

        /** Long enough for everyone who waited for the same answer, and too short to notice once the keys are back. */
        val SHARED_FAILURE: Duration = Duration.ofMillis(100)
    }
}
