package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Every request needs a valid signed customer token that names the customer by a UUID in its {@code sub} claim. Closing an
 * account also needs the {@code accounts:write} scope. A refusal, whether the token is missing or invalid or lacks the
 * scope, goes through {@link ApiExceptionHandler}, so it has the same problem body as every other error.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	private static final JwtAuthenticationConverter AUTHENTICATION = new JwtAuthenticationConverter();

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		AuthenticationEntryPoint refuse = (request, response, ex) -> exceptionResolver.resolveException(request,
				response, null, ex);
		AccessDeniedHandler deny = (request, response, ex) -> exceptionResolver.resolveException(request, response,
				null, ex);
		return http.authorizeHttpRequests(requests -> requests
				// Closing cannot be undone, so a read-only sign-in may not do it (close-account.md Rule 2).
				.requestMatchers(HttpMethod.POST, "/api/v1/accounts/*/close").hasAuthority("SCOPE_accounts:write")
				.anyRequest().authenticated())
			// The resource server answers an invalid token or a missing scope itself, so it needs both handlers as well.
			.oauth2ResourceServer(resourceServer -> resourceServer
				.jwt(jwt -> jwt.jwtAuthenticationConverter(SecurityConfiguration::requireCustomerId))
				.authenticationEntryPoint(refuse)
				.accessDeniedHandler(deny))
			.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(refuse).accessDeniedHandler(deny))
			// Stateless bearer tokens: no session, and no cookie for CSRF to forge.
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(AbstractHttpConfigurer::disable)
			.build();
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
