package io.github.alexandervoyuev.ledgerpayments.gateway;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.JwkSetUriJwtDecoderBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Stops a request to the API whose token is missing, or is not genuine, current and ours (sign-in.md Rule 3). Permissions
 * and owners are not checked here but in the services, which check the token again as well (Q6). A refusal goes through
 * {@link ApiExceptionHandler}.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	/** A token ends when it says so. Spring would accept it for 60 seconds more (sign-in.md Q15). */
	@Bean
	OAuth2TokenValidator<Jwt> noExtraTime() {
		return new JwtTimestampValidator(Duration.ZERO);
	}

	/**
	 * How long to wait for the identity provider's keys. Spring would wait 30 seconds while it is down, and Anna with it
	 * (sign-in.md Rule 7). Spring's own client for them needs the deprecated {@code RestOperations}, so ours takes its
	 * place, behind the same cache of 5 minutes. Keycloak signs with RS256, which is also Spring's default.
	 */
	@Bean
	JwkSetUriJwtDecoderBuilderCustomizer shortWaitForKeys(
			@Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String keysAddress,
			@Value("${identity-provider.connect-timeout}") Duration connectTimeout,
			@Value("${identity-provider.read-timeout}") Duration readTimeout) {
		SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
		requests.setConnectTimeout(connectTimeout);
		requests.setReadTimeout(readTimeout);
		IdentityProviderKeysClient keys = new IdentityProviderKeysClient(requests, keysAddress);
		JWKSource<SecurityContext> cachedKeys = JWKSourceBuilder.create(keys)
			.refreshAheadCache(false)
			.rateLimited(false)
			.build();
		return decoder -> decoder.jwtProcessorCustomizer(processor -> processor.setJWSKeySelector(
				keys.refusingToGuessWhileDown(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, cachedKeys))));
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		AuthenticationEntryPoint refuse = (request, response, ex) -> exceptionResolver.resolveException(request,
				response, null, ex);
		return http.authorizeHttpRequests(requests -> requests
				.requestMatchers("/api/v1/**").authenticated()
				// Every route is under /api/v1. What is left is the health check, and addresses that do not exist: 404 for
				// everyone, /internal/** included.
				.anyRequest().permitAll())
			// The resource server answers an invalid token itself, so it needs the entry point as well.
			.oauth2ResourceServer(resourceServer -> resourceServer.jwt(Customizer.withDefaults())
				.authenticationEntryPoint(refuse)
				.withObjectPostProcessor(refuseAlsoWhenNoTokenCanBeChecked(refuse)))
			.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(refuse))
			// Stateless bearer tokens: no session, and no cookie for CSRF to forge.
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(AbstractHttpConfigurer::disable)
			.build();
	}

	/** Spring would throw on that a token cannot be checked, and the caller would get a 500 (sign-in.md Q10). */
	private static ObjectPostProcessor<BearerTokenAuthenticationFilter> refuseAlsoWhenNoTokenCanBeChecked(
			AuthenticationEntryPoint refuse) {
		AuthenticationEntryPointFailureHandler failureHandler = new AuthenticationEntryPointFailureHandler(refuse);
		failureHandler.setRethrowAuthenticationServiceException(false);
		return new ObjectPostProcessor<>() {
			@Override
			public <F extends BearerTokenAuthenticationFilter> F postProcess(F filter) {
				filter.setAuthenticationFailureHandler(failureHandler);
				return filter;
			}
		};
	}

}
