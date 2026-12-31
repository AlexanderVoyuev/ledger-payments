package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.JwkSetUriJwtDecoderBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.authorization.AuthorityAuthorizationManager.hasAuthority
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.authorization.AuthorizationManagers.anyOf
import org.springframework.security.config.ObjectPostProcessor
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler
import org.springframework.web.servlet.HandlerExceptionResolver
import java.time.Duration
import java.util.UUID

/**
 * Every request needs a token that names the customer or the bank officer by a UUID in its `sub` claim. Sending a
 * transfer also needs the `transfers:write` scope, and looking up one's own `transfers:read` (sign-in.md Rule 5).
 * Reversing a transfer, or looking up any customer's, needs `ledger:admin` and no scope of a customer or a service
 * (reverse-transfer.md Rule 1). A refusal, whether the token is missing or invalid or lacks the scope, goes through
 * [ApiExceptionHandler], so it has the same problem body as every other error.
 */
@Configuration(proxyBeanMethods = false)
internal class SecurityConfiguration {
    /** A token ends when it says so. Spring would accept it for 60 seconds more (sign-in.md Q15). */
    @Bean
    fun noExtraTime(): OAuth2TokenValidator<Jwt> = JwtTimestampValidator(Duration.ZERO)

    /**
     * How long to wait for the identity provider's keys. Spring would wait 30 seconds while it is down, and Anna with
     * it (sign-in.md Rule 7). Ours sits behind the same cache of 5 minutes as Spring's own client. Keycloak signs with
     * RS256, which is also Spring's default.
     */
    @Bean
    fun shortWaitForKeys(
        @Value("\${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") keysAddress: String,
        @Value("\${identity-provider.connect-timeout}") connectTimeout: Duration,
        @Value("\${identity-provider.read-timeout}") readTimeout: Duration,
    ): JwkSetUriJwtDecoderBuilderCustomizer {
        val requests =
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(connectTimeout)
                setReadTimeout(readTimeout)
            }
        val keys = IdentityProviderKeysClient(requests, keysAddress)
        val cachedKeys =
            JWKSourceBuilder
                .create(keys)
                .refreshAheadCache(false)
                .rateLimited(false)
                .build()
        val selector = keys.refusingToGuessWhileDown(JWSVerificationKeySelector(JWSAlgorithm.RS256, cachedKeys))
        return JwkSetUriJwtDecoderBuilderCustomizer { decoder ->
            decoder.jwtProcessorCustomizer { it.jwsKeySelector = selector }
        }
    }

    @Bean
    fun customerSecurityFilterChain(
        http: HttpSecurity,
        @Qualifier("handlerExceptionResolver") exceptionResolver: HandlerExceptionResolver,
    ): SecurityFilterChain {
        val refuse =
            AuthenticationEntryPoint { request, response, ex ->
                exceptionResolver.resolveException(request, response, null, ex)
            }
        val deny =
            AccessDeniedHandler { request, response, ex ->
                exceptionResolver.resolveException(request, response, null, ex)
            }
        return http
            .authorizeHttpRequests { requests ->
                requests
                    .requestMatchers(HttpMethod.POST, "/api/v1/transfers")
                    .hasAuthority("SCOPE_transfers:write")
                    .requestMatchers(HttpMethod.POST, "/api/v1/transfers/*/reversal")
                    .access(ONLY_A_BANK_OFFICER)
                    // Every method: Spring MVC answers HEAD with the GET handler.
                    .requestMatchers("/api/v1/transfers/*")
                    .access(anyOf(hasAuthority("SCOPE_transfers:read"), ONLY_A_BANK_OFFICER))
                    .anyRequest()
                    .authenticated()
            }
            // The resource server answers an invalid token or a missing scope itself, so it needs both handlers too.
            .oauth2ResourceServer { resourceServer ->
                resourceServer
                    .jwt { it.jwtAuthenticationConverter(::requireId) }
                    .authenticationEntryPoint(refuse)
                    .accessDeniedHandler(deny)
                    .withObjectPostProcessor(refuseAlsoWhenNoTokenCanBeChecked(refuse))
            }.exceptionHandling { it.authenticationEntryPoint(refuse).accessDeniedHandler(deny) }
            // Stateless bearer tokens: no session, and no cookie for CSRF to forge.
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .csrf { it.disable() }
            .build()
    }

    /** Spring would throw on that a token cannot be checked, and the caller would get a 500 (sign-in.md Q10). */
    private fun refuseAlsoWhenNoTokenCanBeChecked(refuse: AuthenticationEntryPoint) =
        object : ObjectPostProcessor<BearerTokenAuthenticationFilter> {
            override fun <F : BearerTokenAuthenticationFilter> postProcess(filter: F): F {
                filter.setAuthenticationFailureHandler(
                    AuthenticationEntryPointFailureHandler(refuse).apply {
                        setRethrowAuthenticationServiceException(false)
                    },
                )
                return filter
            }
        }

    private fun requireId(token: Jwt): AbstractAuthenticationToken {
        // An empty or blank customer id is not a UUID either.
        if (token.subject?.let(::isUuid) != true) {
            throw InvalidBearerTokenException("The token carries no customer or officer id that is a UUID")
        }
        return checkNotNull(AUTHENTICATION.convert(token))
    }

    private fun isUuid(value: String) = runCatching { UUID.fromString(value) }.isSuccess

    private companion object {
        val AUTHENTICATION = JwtAuthenticationConverter()

        val ONLY_A_BANK_OFFICER =
            AuthorizationManager<RequestAuthorizationContext> { signIn, _ ->
                AuthorizationDecision(isOnlyABankOfficer(signIn.get()))
            }
    }
}

private val CUSTOMER_PERMISSIONS =
    setOf("SCOPE_accounts:read", "SCOPE_accounts:write", "SCOPE_transfers:read", "SCOPE_transfers:write")

private const val SERVICE_PERMISSION = "SCOPE_ledger:book"

/**
 * An officer's sign-in that may also act as a customer (sign-in.md Q14) or as a service (book-journal-entry.md Q17) is
 * misconfigured, and is no officer's.
 */
internal fun isOnlyABankOfficer(signIn: Authentication): Boolean {
    val permissions = signIn.authorities.map { it.authority }
    return "SCOPE_ledger:admin" in permissions &&
        permissions.none { it in CUSTOMER_PERMISSIONS || it == SERVICE_PERMISSION }
}
