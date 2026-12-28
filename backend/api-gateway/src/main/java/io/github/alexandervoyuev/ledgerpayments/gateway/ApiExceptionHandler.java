package io.github.alexandervoyuev.ledgerpayments.gateway;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	/** The same answer as the ledger's own, whichever check failed (sign-in.md Rule 3). */
	@ExceptionHandler
	ProblemDetail unauthenticated(AuthenticationException ex, HttpServletRequest request) {
		return problem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to use this API", request);
	}

	/**
	 * Nobody knows whether the token is good, because the identity provider does not answer. Anna may be signed in, so she
	 * is not sent to a sign-in that is down as well (sign-in.md Q10).
	 */
	@ExceptionHandler
	ProblemDetail tokenCannotBeChecked(AuthenticationServiceException ex, HttpServletRequest request) {
		log.warn("No token can be checked: {}", ex.getMessage());
		return problem(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE",
				"Your sign-in cannot be checked right now. Try again later", request);
	}

	private static ProblemDetail problem(HttpStatus status, String code, String detail, HttpServletRequest request) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setInstance(URI.create(request.getRequestURI()));
		problem.setProperty("code", code);
		return problem;
	}

}
