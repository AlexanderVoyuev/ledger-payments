package io.github.alexandervoyuev.ledgerpayments.gateway;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Stops a request to the API whose token is missing, or is not genuine, current and ours (sign-in.md Rule 3). Permissions
 * and owners are not checked here but in the services, which check the token again as well (Q6). A refusal goes through
 * {@link ApiExceptionHandler}.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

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
				.authenticationEntryPoint(refuse))
			.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(refuse))
			// Stateless bearer tokens: no session, and no cookie for CSRF to forge.
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(AbstractHttpConfigurer::disable)
			.build();
	}

}
