package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.net.URI;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountClosedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountLimitReachedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotEmptyException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.CurrencyMismatchException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.EntryNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.IdempotencyKeyReusedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InsufficientFundsException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InvalidCursorException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InvalidJournalEntryException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.MissingPermissionException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.UnknownAccountException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.UnsupportedCurrencyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice
class ApiExceptionHandler implements ResponseBodyAdvice<ProblemDetail> {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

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
	ProblemDetail invalidCursor(InvalidCursorException ex) {
		return validationFailed(ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail unsupportedCurrency(UnsupportedCurrencyException ex) {
		return validationFailed(ex.getMessage());
	}

	/** An entry only a broken caller sends, such as postings that do not balance (book-journal-entry.md Q4). */
	@ExceptionHandler
	ProblemDetail invalidJournalEntry(InvalidJournalEntryException ex) {
		return validationFailed(ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail unauthenticated(AuthenticationException ex) {
		return problem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to use this API");
	}

	/**
	 * Nobody knows whether the token is good, because the identity provider does not answer. Anna may be signed in, so she
	 * is not sent to a sign-in that is down as well (sign-in.md Q10).
	 */
	@ExceptionHandler
	ProblemDetail tokenCannotBeChecked(AuthenticationServiceException ex) {
		log.warn("No token can be checked: {}", ex.getMessage());
		return problem(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE",
				"Your sign-in cannot be checked right now. Try again later");
	}

	@ExceptionHandler
	ProblemDetail missingPermission(AccessDeniedException ex) {
		return problem(HttpStatus.FORBIDDEN, "MISSING_PERMISSION", "This sign-in lacks the permission this request needs");
	}

	/** The caller may book, but not this entry, for example a service booking from SETTLEMENT. */
	@ExceptionHandler
	ProblemDetail missingPermissionToBook(MissingPermissionException ex) {
		return problem(HttpStatus.FORBIDDEN, "MISSING_PERMISSION", ex.getMessage());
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

	/** A posting in another currency than its account's (book-journal-entry.md Rule 2, Q18). */
	@ExceptionHandler
	ProblemDetail currencyMismatch(CurrencyMismatchException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "CURRENCY_MISMATCH", ex.getMessage());
	}

	/**
	 * A posting to an account that does not exist (book-journal-entry.md Rule 2, Q18): 422, so a caller never takes it
	 * for the 404 of a wrong URL.
	 */
	@ExceptionHandler
	ProblemDetail unknownAccount(UnknownAccountException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_FOUND", ex.getMessage());
	}

	/** A debit that would take a customer account below zero (book-journal-entry.md Rule 3). */
	@ExceptionHandler
	ProblemDetail insufficientFunds(InsufficientFundsException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS", ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail accountClosed(AccountClosedException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_CLOSED", ex.getMessage());
	}

	/**
	 * Nothing to reverse (reverse-journal-entry.md Rule 6, Q9): 422, so a caller never takes it for the 404 of a wrong
	 * URL.
	 */
	@ExceptionHandler
	ProblemDetail entryNotFound(EntryNotFoundException ex) {
		return problem(HttpStatus.UNPROCESSABLE_CONTENT, "ENTRY_NOT_FOUND", ex.getMessage());
	}

	@Override
	public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
		return returnType.getParameterType() == ProblemDetail.class;
	}

	/** Every error names the address that was asked for, without its query. */
	@Override
	public ProblemDetail beforeBodyWrite(ProblemDetail problem, MethodParameter returnType, MediaType contentType,
			Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request,
			ServerHttpResponse response) {
		problem.setInstance(URI.create(request.getURI().getRawPath()));
		return problem;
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
