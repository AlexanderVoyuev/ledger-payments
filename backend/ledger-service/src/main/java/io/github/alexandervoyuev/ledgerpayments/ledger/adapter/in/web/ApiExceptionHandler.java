package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountClosedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountLimitReachedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotEmptyException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.IdempotencyKeyReusedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.UnsupportedCurrencyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
class ApiExceptionHandler {

	@ExceptionHandler
	ProblemDetail invalidRequest(MethodArgumentNotValidException ex) {
		return validationFailed(ex.getBody().getDetail());
	}

	@ExceptionHandler
	ProblemDetail unreadableBody(HttpMessageNotReadableException ex) {
		return validationFailed("The request body is missing or not valid JSON");
	}

	@ExceptionHandler
	ProblemDetail invalidParameter(HandlerMethodValidationException ex) {
		return validationFailed(ex.getBody().getDetail());
	}

	@ExceptionHandler
	ProblemDetail missingHeader(MissingRequestHeaderException ex) {
		return validationFailed("Header " + ex.getHeaderName() + " is required");
	}

	@ExceptionHandler
	ProblemDetail malformedParameter(MethodArgumentTypeMismatchException ex) {
		return validationFailed("Parameter " + ex.getName() + " is not valid");
	}

	@ExceptionHandler
	ProblemDetail unsupportedCurrency(UnsupportedCurrencyException ex) {
		return validationFailed(ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail unauthenticated(AuthenticationException ex) {
		return problem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to use this API");
	}

	@ExceptionHandler
	ProblemDetail missingPermission(AccessDeniedException ex) {
		return problem(HttpStatus.FORBIDDEN, "MISSING_PERMISSION", "This sign-in may not change accounts");
	}

	@ExceptionHandler
	ProblemDetail accountNotFound(AccountNotFoundException ex) {
		return problem(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail idempotencyKeyReused(IdempotencyKeyReusedException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED", ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail accountLimitReached(AccountLimitReachedException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_LIMIT_REACHED", ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail accountNotEmpty(AccountNotEmptyException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_EMPTY", ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail accountClosed(AccountClosedException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_CLOSED", ex.getMessage());
	}

	private static ProblemDetail validationFailed(String detail) {
		return problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
	}

	private static ProblemDetail problem(HttpStatus status, String code, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setProperty("code", code);
		return problem;
	}

}
