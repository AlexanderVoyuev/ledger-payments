package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasAuthority;
import static org.springframework.security.authorization.AuthorizationManagers.allOf;
import static org.springframework.security.authorization.AuthorizationManagers.not;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.JwkSetUriJwtDecoderBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Two kinds of caller. On {@code /internal/**} another service signs in as itself, not as a customer, and needs the
 * {@code ledger:book} scope (book-journal-entry.md Q11); a bank officer with {@code ledger:admin} may book as well
 * (Q12), but not reverse (reverse-journal-entry.md Rule 7). Everywhere else a request needs a customer token that names the
 * customer by a UUID in its {@code sub} claim. Opening and closing an account also need the {@code accounts:write} scope,
 * and reading it or its posting history the {@code accounts:read} scope (sign-in.md Rule 5). A
 * refusal, whether the token is missing or invalid or lacks the scope, goes through {@link ApiExceptionHandler}, so it
 * has the same problem body as every other error.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	private static final JwtAuthenticationConverter AUTHENTICATION = new JwtAuthenticationConverter();

	private static final Set<String> CUSTOMER_PERMISSIONS = Set.of("SCOPE_accounts:read", "SCOPE_accounts:write",
			"SCOPE_transfers:read", "SCOPE_transfers:write");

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

	/** Checked first, so a service's token, whose {@code sub} names the service, never reaches the customer chain. */
	@Bean
	@Order(1)
	SecurityFilterChain internalSecurityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		return statelessBearer(http.securityMatcher("/internal/**")
			.authorizeHttpRequests(requests -> requests
				// A service books, and a bank officer books the first money from SETTLEMENT (book-journal-entry.md Rule 7,
				// Q12), but no identity is both (Rule 6, Q17).
				.requestMatchers(HttpMethod.POST, "/internal/bookings")
				.access((caller, request) -> new AuthorizationDecision(isEitherServiceOrOfficer(caller.get())))
				// Only a service reverses, never an officer, not even one who may also book (reverse-journal-entry.md Rule 7).
				.requestMatchers(HttpMethod.POST, "/internal/reversals")
				.access(allOf(hasAuthority("SCOPE_ledger:book"), not(hasAuthority("SCOPE_ledger:admin"))))
				.anyRequest().hasAuthority("SCOPE_ledger:book")), AUTHENTICATION::convert, exceptionResolver);
	}

	/**
	 * A sign-in with exactly one of the permission to book and the officer's permission. One with both is misconfigured
	 * and books nothing, so neither permission wins (book-journal-entry.md Q17). So is an officer's that is a customer's
	 * as well (sign-in.md Q14).
	 */
	private static boolean isEitherServiceOrOfficer(Authentication caller) {
		Set<String> permissions = caller.getAuthorities()
			.stream()
			.map(GrantedAuthority::getAuthority)
			.collect(Collectors.toSet());
		boolean service = permissions.contains("SCOPE_ledger:book");
		boolean officer = permissions.contains("SCOPE_ledger:admin");
		boolean customer = !Collections.disjoint(permissions, CUSTOMER_PERMISSIONS);
		return service != officer && !(officer && customer);
	}

	@Bean
	@Order(2)
	SecurityFilterChain customerSecurityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		return statelessBearer(http.authorizeHttpRequests(requests -> requests
				// A read-only sign-in may not open an account, or close one (close-account.md Q9).
				.requestMatchers(HttpMethod.POST, "/api/v1/accounts", "/api/v1/accounts/*/close")
				.hasAuthority("SCOPE_accounts:write")
				// An account and its history need the permission to read accounts (sign-in.md Q7). Every method: Spring MVC
				// answers HEAD with the GET handler.
				.requestMatchers("/api/v1/accounts/*", "/api/v1/accounts/*/postings").hasAuthority("SCOPE_accounts:read")
				.anyRequest().authenticated()), SecurityConfiguration::requireCustomerId, exceptionResolver);
	}

	private static SecurityFilterChain statelessBearer(HttpSecurity http,
			Converter<Jwt, AbstractAuthenticationToken> authentication, HandlerExceptionResolver exceptionResolver) {
		AuthenticationEntryPoint refuse = (request, response, ex) -> exceptionResolver.resolveException(request,
				response, null, ex);
		AccessDeniedHandler deny = (request, response, ex) -> exceptionResolver.resolveException(request, response,
				null, ex);
		// The resource server answers an invalid token or a missing scope itself, so it needs both handlers as well.
		return http.oauth2ResourceServer(resourceServer -> resourceServer
				.jwt(jwt -> jwt.jwtAuthenticationConverter(authentication))
				.authenticationEntryPoint(refuse)
				.accessDeniedHandler(deny)
				.withObjectPostProcessor(refuseAlsoWhenNoTokenCanBeChecked(refuse)))
			.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(refuse).accessDeniedHandler(deny))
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

	private static AbstractAuthenticationToken requireCustomerId(Jwt token) {
		// An empty or blank customer id is not a UUID either.
		if (token.getSubject() == null || !isUuid(token.getSubject())) {
			throw new InvalidBearerTokenException("The token carries no customer id that is a UUID");
		}
		return AUTHENTICATION.convert(token);
	}

	private static boolean isUuid(String value) {
		try {
			UUID.fromString(value);
			return true;
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

}
