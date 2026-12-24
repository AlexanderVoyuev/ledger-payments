package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.CurrencyMismatchException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InsufficientFundsException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.MissingPermissionException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.UnknownAccountException;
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

@WebMvcTest(BookingController.class)
@Import(SecurityConfiguration.class)
class BookingControllerTest {

	private static final Instant BOOKED_AT = Instant.parse("2026-12-22T10:15:30Z");

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43");

	private final MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private BookJournalEntryUseCase booking;

	BookingControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	/**
	 * The calling service signs in as itself, not as a customer (book-journal-entry.md Q11), so its token names the
	 * service. The token goes through the real decoder path, so the service's own identity is what is checked.
	 */
	@Test
	void booksThePostingsForAServiceWithThePermissionToBook() {
		givenTheTransfersServiceToken();
		UUID entryId = UUID.fromString("e1a7c3d9-2b4f-4e68-9a1c-5d7f3b9e2c40");
		given(booking.book(new JournalEntry(List.of(new Posting(ANNA, new Money(-5000, Currency.EUR)),
				new Posting(JOHN, new Money(5000, Currency.EUR)))), new BookingSource("transfers-service", "T1", BookingKind.TRANSFER), Booker.SERVICE))
			.willReturn(new BookingResult.Booked(new BookedEntry(entryId, BOOKED_AT,
					List.of(new BookedPosting(new Posting(ANNA, new Money(-5000, Currency.EUR)), new Money(50, Currency.EUR)),
							new BookedPosting(new Posting(JOHN, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR))))));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T1")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(201);
		assertThat(response).bodyJson().isEqualTo("""
				{"id": "e1a7c3d9-2b4f-4e68-9a1c-5d7f3b9e2c40", "bookedAt": "2026-12-22T10:15:30Z", "postings": [
				  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR", "balanceAfterMinor": 50},
				  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR", "balanceAfterMinor": 5000}]}""");
	}

	/**
	 * A repeat of T1 (book-journal-entry.md Rule 5) gets the first answer again, marked as a repeat (web-rules.md): the
	 * same status and body, with {@code Idempotent-Replayed: true}.
	 */
	@Test
	void answersARepeatedRequestWithTheFirstAnswerMarkedAsARepeat() {
		givenTheTransfersServiceToken();
		UUID entryId = UUID.fromString("e1a7c3d9-2b4f-4e68-9a1c-5d7f3b9e2c40");
		given(booking.book(new JournalEntry(List.of(new Posting(ANNA, new Money(-5000, Currency.EUR)),
				new Posting(JOHN, new Money(5000, Currency.EUR)))), new BookingSource("transfers-service", "T1", BookingKind.TRANSFER),
				Booker.SERVICE))
			.willReturn(new BookingResult.Replayed(new BookedEntry(entryId, BOOKED_AT,
					List.of(new BookedPosting(new Posting(ANNA, new Money(-5000, Currency.EUR)), new Money(50, Currency.EUR)),
							new BookedPosting(new Posting(JOHN, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR))))));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T1")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(201).hasHeader("Idempotent-Replayed", "true");
		assertThat(response).bodyJson().isEqualTo("""
				{"id": "e1a7c3d9-2b4f-4e68-9a1c-5d7f3b9e2c40", "bookedAt": "2026-12-22T10:15:30Z", "postings": [
				  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR", "balanceAfterMinor": 50},
				  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR", "balanceAfterMinor": 5000}]}""");
	}

	/**
	 * A valid identity without the permission to book (book-journal-entry.md Rule 6): a customer's own token, even one
	 * that may move their money, cannot book directly.
	 */
	@Test
	void refusesToBookForACallerWithoutThePermissionToBook() {
		given(jwtDecoder.decode("token-for-anna")).willReturn(Jwt.withTokenValue("token-for-anna")
			.header("alg", "RS256")
			.subject("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64")
			.claim("scope", "accounts:read accounts:write")
			.build());

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer token-for-anna")
			.header("Idempotency-Key", "T2")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		verifyNoInteractions(booking);
	}

	/**
	 * An identity is either a service that books or a bank officer, never both (book-journal-entry.md Rule 6, Q17). A
	 * sign-in with both permissions is misconfigured, and books nothing: neither permission wins.
	 */
	@Test
	void refusesToBookForACallerWithBothThePermissionToBookAndTheOfficersPermission() {
		given(jwtDecoder.decode("misconfigured-token")).willReturn(Jwt.withTokenValue("misconfigured-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book ledger:admin")
			.build());

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer misconfigured-token")
			.header("Idempotency-Key", "T12")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		verifyNoInteractions(booking);
	}

	/**
	 * Postings that do not balance are an invalid request, which only a broken caller sends (book-journal-entry.md
	 * Rule 1, Q4). The entry is checked before anything is locked or booked.
	 */
	@Test
	void refusesPostingsThatDoNotBalanceAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T4")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 4999, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		assertThat(response).bodyJson().extractingPath("$.detail").isEqualTo("The postings do not balance");
		verifyNoInteractions(booking);
	}

	/**
	 * A booking is unique by its caller, the caller's id and its kind (book-journal-entry.md Rule 5, Q9), so a request
	 * that does not say its kind is an invalid request, and nothing is booked.
	 */
	@Test
	void refusesARequestWithoutAKindAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T11")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/**
	 * A reversal is asked for by naming the transfer, never by sending postings (reverse-journal-entry.md Q1): otherwise a
	 * "reversal" could move any amount between any customers. So it is no kind of booking here, and nothing is booked.
	 */
	@Test
	void refusesAReversalWithTheCallersOwnPostingsAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T1")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "REVERSAL", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": 5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": -5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/**
	 * The caller's id for a booking is its Idempotency-Key (book-journal-entry.md Rule 5, Q20). One of only spaces is no
	 * id, so the request is invalid, and nothing is booked.
	 */
	@Test
	void refusesABlankIdempotencyKeyAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "   ")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/**
	 * The caller's id is at most 255 characters, as an Idempotency-Key is for accounts (book-journal-entry.md Rule 5,
	 * Q20). One character more is an invalid request, and nothing is booked.
	 */
	@Test
	void refusesAnIdempotencyKeyLongerThan255CharactersAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "k".repeat(256))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/**
	 * A posting that is not there is no posting (book-journal-entry.md Rule 1): a request whose list holds a null is an
	 * invalid request, and nothing is booked.
	 */
	@Test
	void refusesARequestWithAMissingPostingAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T13")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  null]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/** A request without postings books nothing: an invalid request (book-journal-entry.md Rule 1, Q4). */
	@Test
	void refusesARequestWithoutPostingsAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T5")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER"}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/**
	 * A bank officer puts the first money into a customer account from SETTLEMENT, signed in with the admin permission
	 * (book-journal-entry.md Rule 7, Q12). The booking is made as the officer's.
	 */
	@Test
	void booksTheFirstMoneyForABankOfficer() {
		given(jwtDecoder.decode("officer-token")).willReturn(Jwt.withTokenValue("officer-token")
			.header("alg", "RS256")
			.subject("4a9c2e71-8d3b-4f06-a5e1-9c7d2b4f8e13")
			.claim("scope", "ledger:admin")
			.build());
		UUID settlement = UUID.fromString("c7d2e9a4-1b3f-4a68-9e05-8f4b2d6a1c37");
		UUID entryId = UUID.fromString("e2b8d4f1-6a3c-4e97-8b05-1d9f7c3a2e64");
		given(booking.book(new JournalEntry(List.of(new Posting(settlement, new Money(-10000, Currency.EUR)),
				new Posting(ANNA, new Money(10000, Currency.EUR)))), new BookingSource("4a9c2e71-8d3b-4f06-a5e1-9c7d2b4f8e13", "F1", BookingKind.FIRST_MONEY), Booker.OFFICER))
			.willReturn(new BookingResult.Booked(new BookedEntry(entryId, BOOKED_AT,
					List.of(new BookedPosting(new Posting(settlement, new Money(-10000, Currency.EUR)),
							new Money(-10000, Currency.EUR)),
							new BookedPosting(new Posting(ANNA, new Money(10000, Currency.EUR)), new Money(10000, Currency.EUR))))));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer officer-token")
			.header("Idempotency-Key", "F1")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "FIRST_MONEY", "postings": [
					  {"accountId": "c7d2e9a4-1b3f-4a68-9e05-8f4b2d6a1c37", "amountMinor": -10000, "currency": "EUR"},
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": 10000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(201);
		assertThat(response).bodyJson().isEqualTo("""
				{"id": "e2b8d4f1-6a3c-4e97-8b05-1d9f7c3a2e64", "bookedAt": "2026-12-22T10:15:30Z", "postings": [
				  {"accountId": "c7d2e9a4-1b3f-4a68-9e05-8f4b2d6a1c37", "amountMinor": -10000, "currency": "EUR", "balanceAfterMinor": -10000},
				  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": 10000, "currency": "EUR", "balanceAfterMinor": 10000}]}""");
	}

	/**
	 * A posting in another currency than its account's is a business rejection, "currency mismatch"
	 * (book-journal-entry.md Rule 2, Q18).
	 */
	@Test
	void refusesAPostingInAnotherCurrencyThanItsAccountAsACurrencyMismatch() {
		givenTheTransfersServiceToken();
		given(booking.book(new JournalEntry(List.of(new Posting(ANNA, new Money(-5000, Currency.EUR)),
				new Posting(JOHN, new Money(5000, Currency.EUR)))), new BookingSource("transfers-service", "T7", BookingKind.TRANSFER), Booker.SERVICE))
			.willThrow(new CurrencyMismatchException(JOHN, Currency.USD, Currency.EUR));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T7")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("CURRENCY_MISMATCH");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("Account b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43 is in USD, not EUR");
	}

	/**
	 * A posting to an account that does not exist is a business rejection, "account not found": 422, not the 404 of a
	 * missing route (book-journal-entry.md Rule 2, Q18).
	 */
	@Test
	void refusesAPostingToAnAccountThatDoesNotExistAsAccountNotFound() {
		givenTheTransfersServiceToken();
		given(booking.book(new JournalEntry(List.of(new Posting(ANNA, new Money(-5000, Currency.EUR)),
				new Posting(JOHN, new Money(5000, Currency.EUR)))), new BookingSource("transfers-service", "T8", BookingKind.TRANSFER), Booker.SERVICE))
			.willThrow(new UnknownAccountException(JOHN));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T8")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_FOUND");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("Account b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43 was not found");
	}

	/**
	 * A debit that would take a customer account below zero is a business rejection, "insufficient funds"
	 * (book-journal-entry.md Rule 3).
	 */
	@Test
	void refusesAnEntryThatWouldTakeACustomerAccountBelowZeroAsInsufficientFunds() {
		givenTheTransfersServiceToken();
		given(booking.book(new JournalEntry(List.of(new Posting(ANNA, new Money(-5000, Currency.EUR)),
				new Posting(JOHN, new Money(5000, Currency.EUR)))), new BookingSource("transfers-service", "T9", BookingKind.TRANSFER), Booker.SERVICE))
			.willThrow(new InsufficientFundsException(ANNA, new Money(4999, Currency.EUR), new Money(-5000, Currency.EUR)));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T9")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_FUNDS");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("Account 6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64 holds 4999 EUR, less than the 5000 it is debited");
	}

	/** The answer shows when the entry was booked, in UTC (book-journal-entry.md Rule 4). */
	@Test
	void answersWithTheTimeTheEntryWasBooked() {
		givenTheTransfersServiceToken();
		given(booking.book(new JournalEntry(List.of(new Posting(ANNA, new Money(-5000, Currency.EUR)),
				new Posting(JOHN, new Money(5000, Currency.EUR)))), new BookingSource("transfers-service", "T10", BookingKind.TRANSFER), Booker.SERVICE))
			.willReturn(new BookingResult.Booked(new BookedEntry(UUID.fromString("e1a7c3d9-2b4f-4e68-9a1c-5d7f3b9e2c40"),
					Instant.parse("2026-12-22T10:15:30Z"),
					List.of(new BookedPosting(new Posting(ANNA, new Money(-5000, Currency.EUR)), new Money(0, Currency.EUR)),
							new BookedPosting(new Posting(JOHN, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR))))));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T10")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(201);
		assertThat(response).bodyJson().extractingPath("$.bookedAt").isEqualTo("2026-12-22T10:15:30Z");
	}

	/** A posting must name its account; without one it is an invalid request (book-journal-entry.md Rule 1, Q4). */
	@Test
	void refusesAPostingWithoutAnAccountIdAsAnInvalidRequest() {
		givenTheTransfersServiceToken();

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T6")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"amountMinor": -5000, "currency": "EUR"},
					  {"accountId": "b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43", "amountMinor": 5000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(booking);
	}

	/**
	 * A service may book transfers, but only a bank officer books to or from SETTLEMENT (book-journal-entry.md Rule 7):
	 * "missing permission", and nothing is booked.
	 */
	@Test
	void refusesAServiceABookingFromSettlement() {
		givenTheTransfersServiceToken();
		UUID settlement = UUID.fromString("c7d2e9a4-1b3f-4a68-9e05-8f4b2d6a1c37");
		given(booking.book(new JournalEntry(List.of(new Posting(settlement, new Money(-10000, Currency.EUR)),
				new Posting(ANNA, new Money(10000, Currency.EUR)))), new BookingSource("transfers-service", "T3", BookingKind.TRANSFER), Booker.SERVICE))
			.willThrow(new MissingPermissionException("Only a bank officer books to or from SETTLEMENT"));

		MvcTestResult response = mvc.post().uri("/internal/bookings")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.header("Idempotency-Key", "T3")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"kind": "TRANSFER", "postings": [
					  {"accountId": "c7d2e9a4-1b3f-4a68-9e05-8f4b2d6a1c37", "amountMinor": -10000, "currency": "EUR"},
					  {"accountId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64", "amountMinor": 10000, "currency": "EUR"}]}""")
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		assertThat(response).bodyJson().extractingPath("$.detail")
			.isEqualTo("Only a bank officer books to or from SETTLEMENT");
	}

	/**
	 * The calling service signs in as itself, not as a customer (book-journal-entry.md Q11): its token names the service
	 * and carries the permission to book.
	 */
	private void givenTheTransfersServiceToken() {
		given(jwtDecoder.decode("transfers-service-token")).willReturn(Jwt.withTokenValue("transfers-service-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book")
			.build());
	}

}
