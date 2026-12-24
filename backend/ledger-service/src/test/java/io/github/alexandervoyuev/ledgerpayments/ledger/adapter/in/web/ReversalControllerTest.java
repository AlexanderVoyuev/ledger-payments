package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.ReverseJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ReversalController.class)
@Import(SecurityConfiguration.class)
class ReversalControllerTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43");

	private final MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private ReverseJournalEntryUseCase reversal;

	ReversalControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	/**
	 * The service that booked T1 names it by its Idempotency-Key and sends nothing else (reverse-journal-entry.md Rule 1,
	 * Q1, Q10). The caller is the service its token names, never the request.
	 */
	@Test
	void reversesTheTransferTheServiceNames() {
		given(jwtDecoder.decode("transfers-service-token")).willReturn(Jwt.withTokenValue("transfers-service-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book")
			.build());
		given(reversal.reverse("transfers-service", "T1")).willReturn(new BookingResult.Booked(new BookedEntry(
				UUID.fromString("c41d7e92-5a3f-4b86-9d20-8e6f1a7b3c05"), Instant.parse("2026-12-23T10:15:30Z"),
				List.of(new BookedPosting(new Posting(ANNA, new Money(5000, Currency.EUR)), new Money(10000, Currency.EUR)),
						new BookedPosting(new Posting(JOHN, new Money(-5000, Currency.EUR)), new Money(0, Currency.EUR))))));

		MvcTestResult response = mvc.post().uri("/internal/reversals")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T1")
			.exchange();

		assertThat(response).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
		assertThat(response).bodyJson().isEqualTo("""
				{"id": "c41d7e92-5a3f-4b86-9d20-8e6f1a7b3c05", "bookedAt": "2026-12-23T10:15:30Z", "postings": [
				  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": 5000, "currency": "EUR", "balanceAfterMinor": 10000},
				  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": -5000, "currency": "EUR", "balanceAfterMinor": 0}]}""");
	}

	/**
	 * A sign-in with both the permission to book and the officer's permission is misconfigured, and reverses nothing:
	 * neither permission wins (reverse-journal-entry.md Rule 7, book-journal-entry.md Q17).
	 */
	@Test
	void refusesToReverseForACallerWithBothThePermissionToBookAndTheOfficersPermission() {
		given(jwtDecoder.decode("misconfigured-token")).willReturn(Jwt.withTokenValue("misconfigured-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book ledger:admin")
			.build());

		MvcTestResult response = mvc.post().uri("/internal/reversals")
			.header(HttpHeaders.AUTHORIZATION, "Bearer misconfigured-token")
			.header("Idempotency-Key", "T1")
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		verifyNoInteractions(reversal);
	}

	/** The Idempotency-Key names the transfer (reverse-journal-entry.md Q1), so without one there is nothing to look for. */
	@Test
	void refusesARequestWithoutAnIdempotencyKeyAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/reversals")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.exchange();

		assertRefusedAsAnInvalidRequest(response);
	}

	/** One of only spaces is no id, as for a booking (book-journal-entry.md Rule 5, Q20). */
	@Test
	void refusesABlankIdempotencyKeyAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/reversals")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "   ")
			.exchange();

		assertRefusedAsAnInvalidRequest(response);
	}

	/** At most 255 characters, as for a booking (book-journal-entry.md Rule 5, Q20); this is one more. */
	@Test
	void refusesAnIdempotencyKeyLongerThan255CharactersAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/reversals")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "k".repeat(256))
			.exchange();

		assertRefusedAsAnInvalidRequest(response);
	}

	private void givenTheTransfersServiceToken() {
		given(jwtDecoder.decode("transfers-service-token")).willReturn(Jwt.withTokenValue("transfers-service-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book")
			.build());
	}

	/** Nothing is reversed. */
	private void assertRefusedAsAnInvalidRequest(MvcTestResult response) {
		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(reversal);
	}

}
