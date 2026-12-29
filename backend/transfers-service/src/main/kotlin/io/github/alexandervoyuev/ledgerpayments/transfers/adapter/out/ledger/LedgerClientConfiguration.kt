package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.ledger

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.http.converter.FormHttpMessageConverter
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter
import org.springframework.web.client.RestClient
import org.springframework.web.client.support.RestClientAdapter
import org.springframework.web.service.invoker.HttpServiceProxyFactory
import org.springframework.web.service.invoker.createClient
import java.net.http.HttpClient
import java.time.Duration

/**
 * This service asks the ledger as itself, never with the customer's token (`book-journal-entry.md` Q11,
 * `open-account.md` Q11): the recovery job has no customer, and a sender may not read the receiver's account.
 */
@Configuration(proxyBeanMethods = false)
internal class LedgerClientConfiguration {
    @Bean
    fun ledgerApi(
        registrations: ClientRegistrationRepository,
        signIns: OAuth2AuthorizedClientService,
        @Value("\${ledger-service.url}") url: String,
        @Value("\${ledger-service.connect-timeout}") connectTimeout: Duration,
        @Value("\${ledger-service.read-timeout}") readTimeout: Duration,
    ): LedgerApi {
        val requests = requestsThatWait(connectTimeout, readTimeout)
        val asThisService =
            OAuth2ClientHttpRequestInterceptor(signInOfThisService(registrations, signIns, requests)).apply {
                setClientRegistrationIdResolver { REGISTRATION }
                // One sign-in for every request, whoever the customer is.
                setPrincipalResolver { THIS_SERVICE }
                // After the ledger refused it, for example because Keycloak was set up again, sign in anew.
                setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(signIns))
            }
        val ledger =
            RestClient
                .builder()
                .baseUrl(url)
                .requestFactory(requests)
                .requestInterceptor(asThisService)
                .build()
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(ledger)).build().createClient<LedgerApi>()
    }

    /** Spring's own request for a token waits without a limit, and the customer would wait with it. */
    private fun signInOfThisService(
        registrations: ClientRegistrationRepository,
        signIns: OAuth2AuthorizedClientService,
        requests: ClientHttpRequestFactory,
    ): AuthorizedClientServiceOAuth2AuthorizedClientManager {
        val keycloak =
            RestClient
                .builder()
                .requestFactory(requests)
                .configureMessageConverters {
                    it
                        .addCustomConverter(FormHttpMessageConverter())
                        .addCustomConverter(OAuth2AccessTokenResponseHttpMessageConverter())
                }.build()
        val tokens = RestClientClientCredentialsTokenResponseClient().apply { setRestClient(keycloak) }
        return AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, signIns).apply {
            setAuthorizedClientProvider(
                OAuth2AuthorizedClientProviderBuilder
                    .builder()
                    .clientCredentials { it.accessTokenResponseClient(tokens) }
                    .build(),
            )
        }
    }

    private fun requestsThatWait(
        connectTimeout: Duration,
        readTimeout: Duration,
    ): ClientHttpRequestFactory {
        val client =
            HttpClient
                .newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build()
        return ClientHttpRequestFactory { address, method ->
            JdkClientHttpRequestFactory(client)
                .apply { setReadTimeout(TimeLimit.timeFor(readTimeout)) }
                .createRequest(address, method)
        }
    }

    private companion object {
        /** The name of the registration in `application.yaml`. */
        const val REGISTRATION = "ledger-service"

        val THIS_SERVICE =
            AnonymousAuthenticationToken(
                "transfers-service",
                "transfers-service",
                AuthorityUtils.createAuthorityList("ROLE_SERVICE"),
            )
    }
}
