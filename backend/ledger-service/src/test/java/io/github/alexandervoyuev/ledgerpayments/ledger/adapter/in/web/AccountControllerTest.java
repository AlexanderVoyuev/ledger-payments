package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Opened;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Replayed;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountClosedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountLimitReachedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotEmptyException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.IdempotencyKeyReusedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(AccountController.class)
@Import(SecurityConfiguration.class)
class AccountControllerTest {

	private static final String ANNA = "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64";

	private final MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private OpenAccountUseCase openAccount;

	@MockitoBean
	private GetAccountUseCase getAccount;

	@MockitoBean
	private CloseAccountUseCase closeAccount;

	AccountControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	@Test
	void returnsTheIdAndLocationOfTheOpenedAccount() {
		UUID id = UUID.fromString("3f2b8a54-0c1d-4e6f-9a7b-5d8e1c2f4a60");
		given(openAccount.open(UUID.fromString(ANNA), "c1a9e0b7-52d4-4f0a-8b36-7e4d2f9a1c58", Currency.EUR))
			.willReturn(new Opened(new Account(id, UUID.fromString(ANNA), new Money(0L, Currency.EUR), true, Instant.parse("2026-12-20T09:00:00Z"))));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "c1a9e0b7-52d4-4f0a-8b36-7e4d2f9a1c58")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(201)
			.hasHeader("Location", "/api/v1/accounts/3f2b8a54-0c1d-4e6f-9a7b-5d8e1c2f4a60");
		assertThat(response).bodyJson().extractingPath("$.id").isEqualTo("3f2b8a54-0c1d-4e6f-9a7b-5d8e1c2f4a60");
	}

	@Test
	void answersARetryWithTheFirstResponseMarkedAsARepeat() {
		UUID id = UUID.fromString("a4c7e1f9-2b5d-4e83-9f06-7d1b3c8e5a92");
		given(openAccount.open(UUID.fromString(ANNA), "f2d8b4a6-9c1e-4f73-a5b0-3e7c9d1f8b24", Currency.EUR))
			.willReturn(new Replayed(new Account(id, UUID.fromString(ANNA), new Money(0L, Currency.EUR), true, Instant.parse("2026-12-20T09:00:00Z"))));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "f2d8b4a6-9c1e-4f73-a5b0-3e7c9d1f8b24")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(201)
			.hasHeader("Idempotent-Replayed", "true")
			.hasHeader("Location", "/api/v1/accounts/a4c7e1f9-2b5d-4e83-9f06-7d1b3c8e5a92");
		assertThat(response).bodyJson().extractingPath("$.id").isEqualTo("a4c7e1f9-2b5d-4e83-9f06-7d1b3c8e5a92");
	}

	@Test
	void refusesAKeyAlreadyUsedForAnotherRequest() {
		given(openAccount.open(UUID.fromString(ANNA), "e5b1c8d2-3f4a-4b6c-9d7e-8f0a1b2c3d4e", Currency.USD))
			.willThrow(new IdempotencyKeyReusedException());

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "e5b1c8d2-3f4a-4b6c-9d7e-8f0a1b2c3d4e")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "USD"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
	}

	@Test
	void refusesAnAccountOverTheLimit() {
		given(openAccount.open(UUID.fromString(ANNA), "b9d3f5a7-1c2e-4d84-a6f0-5e8c2b4d9a17", Currency.EUR))
			.willThrow(new AccountLimitReachedException(Currency.EUR, 5));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "b9d3f5a7-1c2e-4d84-a6f0-5e8c2b4d9a17")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_LIMIT_REACHED");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("A customer may hold at most 5 open EUR accounts");
	}

	@Test
	void refusesToOpenAnAccountForSomeoneWhoIsNotSignedIn() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "9b1f4c7e-2d8a-4e35-a6c0-8f3d5b7e1a24")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.exchange();

		assertThat(response).hasStatus(401).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHENTICATED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithAnInvalidToken() {
		given(jwtDecoder.decode("invalid-token")).willThrow(new BadJwtException("Jwt expired"));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token")
			.header("Idempotency-Key", "4e8c2a6f-1d3b-4f97-b5e0-7a9c3d1f6b28")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.exchange();

		assertThat(response).hasStatus(401).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHENTICATED");
		verifyNoInteractions(openAccount);
	}

	/** The identity provider is down, so nobody knows whether the token is good (sign-in.md Rule 7, Q10). */
	@Test
	void asksToTryAgainLaterWhenNoTokenCanBeChecked() {
		given(jwtDecoder.decode("annas-token")).willThrow(new JwtException("Read timed out"));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header(HttpHeaders.AUTHORIZATION, "Bearer annas-token")
			.header("Idempotency-Key", "2c7f5e9b-8a14-4d36-b0e2-6f1d9c3a7b58")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.exchange();

		assertThat(response).hasStatus(503).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("TEMPORARILY_UNAVAILABLE");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithATokenWithoutACustomerId() {
		given(jwtDecoder.decode("token-without-customer-id")).willReturn(Jwt.withTokenValue("token-without-customer-id")
			.header("alg", "RS256")
			.claim("scope", "accounts:read accounts:write")
			.build());

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header(HttpHeaders.AUTHORIZATION, "Bearer token-without-customer-id")
			.header("Idempotency-Key", "d3f7a1c9-5e2b-4a86-9c04-1b8e6f2d7a53")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.exchange();

		assertThat(response).hasStatus(401).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHENTICATED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithACustomerIdThatIsNotAUuid() {
		given(jwtDecoder.decode("token-for-anna")).willReturn(Jwt.withTokenValue("token-for-anna")
			.header("alg", "RS256")
			.subject("anna")
			.claim("scope", "accounts:read accounts:write")
			.build());

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header(HttpHeaders.AUTHORIZATION, "Bearer token-for-anna")
			.header("Idempotency-Key", "7b2e9d4a-6c1f-4e83-a5d0-2f9b8c3e1d76")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.exchange();

		assertThat(response).hasStatus(401).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHENTICATED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithAReadOnlySignIn() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "4e7a1c93-b2d8-4f56-8a0e-6c3f9d1b7e25")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(jwt().jwt(token -> token.subject(ANNA).claim("scope", "accounts:read")))
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithoutAnIdempotencyKey() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   " })
	void refusesToOpenAnAccountWithABlankIdempotencyKey(String blankKey) {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", blankKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithAnIdempotencyKeyLongerThan255Characters() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "k".repeat(256))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountWithoutACurrency() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "5f0c1c52-7f0e-4c0e-9d55-0a4a3f1f8f11")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountInAnUnsupportedCurrency() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "0d7b8f0e-3c55-4b0b-8a3e-6a1f2f7c9d42")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "GBP"}""")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void showsTheCurrencyAndBalanceOfAnAccount() {
		UUID id = UUID.fromString("8c4d6e2f-1b3a-4957-8f60-2a9c7e5d3b14");
		given(getAccount.get(id, UUID.fromString(ANNA))).willReturn(Optional.of(new Account(id, UUID.fromString(ANNA), new Money(5000L, Currency.EUR), true, Instant.parse("2026-12-20T09:00:00Z"))));

		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", id)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{
				  "id": "8c4d6e2f-1b3a-4957-8f60-2a9c7e5d3b14",
				  "currency": "EUR",
				  "status": "OPEN",
				  "ledgerBalanceMinor": 5000,
				  "availableBalanceMinor": 5000,
				  "isDefault": true
				}""");
	}

	@Test
	void refusesMalformedJson() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "a7e3d5c1-9b24-4c68-8f17-3d6b0e2a4f95")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"currency\": ")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesAnAccountIdThatIsNotAUuid() {
		MvcTestResult response = mvc.get().uri("/api/v1/accounts/not-a-uuid")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(getAccount);
	}

	@Test
	void reportsAnUnknownAccountAsNotFound() {
		UUID id = UUID.fromString("e2d90b47-6a1c-4f38-b5d2-7c0f8a3e1b96");
		given(getAccount.get(id, UUID.fromString(ANNA))).willReturn(Optional.empty());

		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", id)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(404).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_FOUND");
	}

	/** Refused before the controller, and by it: every error has the fields that the API description requires. */
	@Test
	void namesTheAddressInEveryError() {
		UUID id = UUID.fromString("b81d5e06-2f7a-4c93-a4e8-60d9c37f1b25");
		given(getAccount.get(id, UUID.fromString(ANNA))).willReturn(Optional.empty());

		MvcTestResult notSignedIn = mvc.get().uri("/api/v1/accounts/{id}", id).exchange();
		MvcTestResult unknownAccount = mvc.get().uri("/api/v1/accounts/{id}", id)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(notSignedIn).bodyJson().isStrictlyEqualTo("""
				{"title": "Unauthorized", "status": 401, "detail": "Sign in to use this API",
				 "instance": "/api/v1/accounts/b81d5e06-2f7a-4c93-a4e8-60d9c37f1b25", "code": "UNAUTHENTICATED"}""");
		assertThat(unknownAccount).bodyJson().isStrictlyEqualTo("""
				{"title": "Not Found", "status": 404, "detail": "Account b81d5e06-2f7a-4c93-a4e8-60d9c37f1b25 was not found",
				 "instance": "/api/v1/accounts/b81d5e06-2f7a-4c93-a4e8-60d9c37f1b25", "code": "ACCOUNT_NOT_FOUND"}""");
	}

	@Test
	void showsTheClosedAccount() {
		UUID id = UUID.fromString("5b9e2c7d-4a1f-4d63-8e05-1c7a3f9b2d48");
		given(closeAccount.close(id, UUID.fromString(ANNA), "2c8f4a1e-7d3b-4e96-b0a5-9f1d6c3e8b27"))
			.willReturn(new CloseAccountResult.Closed(new Account(id, UUID.fromString(ANNA), new Money(0L, Currency.EUR),
					true, Instant.parse("2026-12-20T09:00:00Z"), new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z")))));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", id)
			.header("Idempotency-Key", "2c8f4a1e-7d3b-4e96-b0a5-9f1d6c3e8b27")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{
				  "id": "5b9e2c7d-4a1f-4d63-8e05-1c7a3f9b2d48",
				  "currency": "EUR",
				  "status": "CLOSED",
				  "closedAt": "2026-12-20T14:30:00Z",
				  "ledgerBalanceMinor": 0,
				  "availableBalanceMinor": 0,
				  "isDefault": true
				}""");
	}

	@Test
	void marksTheFirstCloseSentAgainToARetry() {
		UUID id = UUID.fromString("8d3f1a6c-2e9b-4c57-a4d0-7b1e5c9f3a62");
		given(closeAccount.close(id, UUID.fromString(ANNA), "4e7b2d9a-1c6f-4a38-b5e0-3f8d6a2c9b17"))
			.willReturn(new CloseAccountResult.Replayed(new Account(id, UUID.fromString(ANNA), new Money(0L, Currency.EUR),
					false, Instant.parse("2026-12-20T09:00:00Z"), new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z")))));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", id)
			.header("Idempotency-Key", "4e7b2d9a-1c6f-4a38-b5e0-3f8d6a2c9b17")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(200).hasHeader("Idempotent-Replayed", "true");
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{
				  "id": "8d3f1a6c-2e9b-4c57-a4d0-7b1e5c9f3a62",
				  "currency": "EUR",
				  "status": "CLOSED",
				  "closedAt": "2026-12-20T14:30:00Z",
				  "ledgerBalanceMinor": 0,
				  "availableBalanceMinor": 0,
				  "isDefault": false
				}""");
	}

	@Test
	void refusesToCloseAnAccountThatIsNotEmpty() {
		UUID id = UUID.fromString("9e4a7c2b-3d1f-4b85-a6e0-8c2d5f1b7a39");
		given(closeAccount.close(id, UUID.fromString(ANNA), "6a3d9f1c-8b2e-4c74-9e15-0d7b4a2f6c83"))
			.willThrow(new AccountNotEmptyException(id));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", id)
			.header("Idempotency-Key", "6a3d9f1c-8b2e-4c74-9e15-0d7b4a2f6c83")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_EMPTY");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("Account 9e4a7c2b-3d1f-4b85-a6e0-8c2d5f1b7a39 is not empty");
	}

	@Test
	void refusesToCloseAnAccountWithAReadOnlySignIn() {
		UUID id = UUID.fromString("4d7b1e9a-2c6f-4a38-b5e1-9f3c8d2a7e60");

		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", id)
			.header("Idempotency-Key", "8f2c6a4e-1b9d-4e57-a3c0-6d4b2f8e1a95")
			.with(jwt().jwt(token -> token.subject(ANNA).claim("scope", "accounts:read")))
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		verifyNoInteractions(closeAccount);
	}

	@Test
	void refusesToCloseAnAccountWithoutAnIdempotencyKey() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", "6e1b4d8a-3f2c-4a97-b5d0-8c7e2f1a9b36")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(closeAccount);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   " })
	void refusesToCloseAnAccountWithABlankIdempotencyKey(String blankKey) {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", "6e1b4d8a-3f2c-4a97-b5d0-8c7e2f1a9b36")
			.header("Idempotency-Key", blankKey)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(closeAccount);
	}

	@Test
	void refusesToCloseAnAccountWithAnIdempotencyKeyLongerThan255Characters() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", "6e1b4d8a-3f2c-4a97-b5d0-8c7e2f1a9b36")
			.header("Idempotency-Key", "k".repeat(256))
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(closeAccount);
	}

	@Test
	void refusesToCloseAnAccountThatIsAlreadyClosed() {
		UUID id = UUID.fromString("2f8d5b1e-7c3a-4e69-a0b4-6d1f9c3e5a72");
		given(closeAccount.close(id, UUID.fromString(ANNA), "c7a3e9f1-4b2d-4d86-9e05-1f8b3d6a2c94"))
			.willThrow(new AccountClosedException(id));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts/{id}/close", id)
			.header("Idempotency-Key", "c7a3e9f1-4b2d-4d86-9e05-1f8b3d6a2c94")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_CLOSED");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("Account 2f8d5b1e-7c3a-4e69-a0b4-6d1f9c3e5a72 is closed");
	}

	/** A customer's usual sign-in, which may read and change their accounts. */
	private static JwtRequestPostProcessor signedInAs(String customerId) {
		return jwt().jwt(token -> token.subject(customerId).claim("scope", "accounts:read accounts:write"));
	}

}
