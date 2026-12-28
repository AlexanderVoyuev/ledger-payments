package io.github.alexandervoyuev.ledgerpayments.transfers

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64

/**
 * Signs customer tokens with a key pair that exists only for this test run, and gives the service a decoder that checks
 * them with the public key.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestTokens {
    @Bean
    fun jwtDecoder(): JwtDecoder = NimbusJwtDecoder.withPublicKey(KEYS.public as RSAPublicKey).build()

    companion object {
        private val KEYS = generateKeys()

        /** Stands in for an identity provider the service does not trust. */
        private val OTHER_KEYS = generateKeys()

        /** Every permission of a customer, as each customer's sign-in has (sign-in.md Q8). */
        fun tokenFor(customerId: String) = sign(customerId, "transfers:read transfers:write", KEYS)

        /** Valid, but may only read transfers. */
        fun readOnlyTokenFor(customerId: String) = sign(customerId, "transfers:read", KEYS)

        /** Valid, but may only send transfers. */
        fun sendOnlyTokenFor(customerId: String) = sign(customerId, "transfers:write", KEYS)

        fun tokenSignedByAnotherKeyFor(customerId: String) =
            sign(customerId, "transfers:read transfers:write", OTHER_KEYS)

        private fun sign(
            customerId: String,
            scope: String,
            keys: KeyPair,
        ): String {
            val issuedAt = Instant.now().epochSecond
            val header = encode("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
            val claims =
                encode(
                    (
                        """{"sub":"$customerId","aud":"ledger-payments","scope":"$scope",""" +
                            """"iat":$issuedAt,"exp":${issuedAt + 3600}}"""
                    ).toByteArray(),
                )
            val signature =
                Signature.getInstance("SHA256withRSA").run {
                    initSign(keys.private)
                    update("$header.$claims".toByteArray())
                    sign()
                }
            return "$header.$claims.${encode(signature)}"
        }

        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun generateKeys(): KeyPair =
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }
}
