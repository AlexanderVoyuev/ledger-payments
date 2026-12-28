package io.github.alexandervoyuev.ledgerpayments.gateway;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ApiExceptionHandler {

	/** The same answer as the ledger's own, whichever check failed (sign-in.md Rule 3). */
	@ExceptionHandler
	ProblemDetail unauthenticated(AuthenticationException ex, HttpServletRequest request) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Sign in to use this API");
		problem.setInstance(URI.create(request.getRequestURI()));
		problem.setProperty("code", "UNAUTHENTICATED");
		return problem;
	}

}
