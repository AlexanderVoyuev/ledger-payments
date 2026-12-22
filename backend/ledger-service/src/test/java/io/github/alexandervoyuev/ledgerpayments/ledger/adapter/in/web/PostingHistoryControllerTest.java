package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetPostingHistoryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryPage;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.PostingLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(PostingHistoryController.class)
@Import(SecurityConfiguration.class)
class PostingHistoryControllerTest {

	private static final String ANNA = "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64";

	private final MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private GetPostingHistoryUseCase postingHistory;

	PostingHistoryControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	/** posting-history.md Rule 1: the lines in the order the use case gives them, newest first. */
	@Test
	void showsEachPostingNewestFirstWithTheBalanceAfterIt() {
		UUID id = UUID.fromString("5b1e9d3c-7a2f-4c86-b0e4-1f6d8a3c9e27");
		given(postingHistory.newestFirst(id, UUID.fromString(ANNA), Optional.empty(), 50)).willReturn(Optional.of(page(
				new PostingLine(UUID.fromString("c3a8e1f5-9b2d-4e70-8a64-2f1d7b9c5e03"), Instant.parse("2026-12-22T10:15:31Z"),
						new BookingSource("transfers-service", "T1", BookingKind.TRANSFER),
						new BookedPosting(new Posting(id, new Money(-5050L, Currency.EUR)), new Money(4950L, Currency.EUR))),
				new PostingLine(UUID.fromString("e7b2d9a4-1c6f-4f38-b05e-8d3a6c2f9e71"), Instant.parse("2026-12-22T10:15:30Z"),
						new BookingSource("officer-1", "officer-request-42", BookingKind.FIRST_MONEY),
						new BookedPosting(new Posting(id, new Money(10000L, Currency.EUR)), new Money(10000L, Currency.EUR))))));

		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", id)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{
				  "items": [
				    {
				      "entryId": "c3a8e1f5-9b2d-4e70-8a64-2f1d7b9c5e03",
				      "bookedAt": "2026-12-22T10:15:31Z",
				      "kind": "TRANSFER",
				      "transferId": "T1",
				      "amountMinor": -5050,
				      "currency": "EUR",
				      "balanceAfterMinor": 4950
				    },
				    {
				      "entryId": "e7b2d9a4-1c6f-4f38-b05e-8d3a6c2f9e71",
				      "bookedAt": "2026-12-22T10:15:30Z",
				      "kind": "FIRST_MONEY",
				      "amountMinor": 10000,
				      "currency": "EUR",
				      "balanceAfterMinor": 10000
				    }
				  ]
				}""");
	}

	/**
	 * posting-history.md Rule 2: a line shows its entry, its time in UTC and its kind; a transfer's line shows the
	 * transfer id as the caller sent it (Q10), and a first-money line leaves the caller's id out (Q4).
	 */
	@Test
	void showsWhatBookedEachLine() {
		UUID id = UUID.fromString("9d4f2b7e-3a1c-4e85-b6d0-7c2e9f1a5b38");
		given(postingHistory.newestFirst(id, UUID.fromString(ANNA), Optional.empty(), 50)).willReturn(Optional.of(page(
				new PostingLine(UUID.fromString("2a7c5e91-4d3b-4f06-9e18-b5c0d7a3f264"), Instant.parse("2026-12-22T10:15:31.123456Z"),
						new BookingSource("transfers-service", "T-42", BookingKind.TRANSFER),
						new BookedPosting(new Posting(id, new Money(-5050L, Currency.EUR)), new Money(4950L, Currency.EUR))),
				new PostingLine(UUID.fromString("6e1b3d8f-2c9a-4b57-a0f4-3d8e5c1b7a92"), Instant.parse("2026-12-22T10:15:30Z"),
						new BookingSource("officer-1", "officer-request-42", BookingKind.FIRST_MONEY),
						new BookedPosting(new Posting(id, new Money(10000L, Currency.EUR)), new Money(10000L, Currency.EUR))))));

		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", id)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{
				  "items": [
				    {
				      "entryId": "2a7c5e91-4d3b-4f06-9e18-b5c0d7a3f264",
				      "bookedAt": "2026-12-22T10:15:31.123456Z",
				      "kind": "TRANSFER",
				      "transferId": "T-42",
				      "amountMinor": -5050,
				      "currency": "EUR",
				      "balanceAfterMinor": 4950
				    },
				    {
				      "entryId": "6e1b3d8f-2c9a-4b57-a0f4-3d8e5c1b7a92",
				      "bookedAt": "2026-12-22T10:15:30Z",
				      "kind": "FIRST_MONEY",
				      "amountMinor": 10000,
				      "currency": "EUR",
				      "balanceAfterMinor": 10000
				    }
				  ]
				}""");
	}

	/**
	 * posting-history.md Rule 3: reading the history needs the permission to read accounts. A sign-in that may only use
	 * transfers is "missing permission", and the history is never read.
	 */
	@Test
	void refusesASignInWithoutThePermissionToReadAccounts() {
		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", "4c8e2a6f-1d3b-4f97-a5e0-9b7d3c1f8a24")
			.with(jwt().jwt(token -> token.subject(ANNA).claim("scope", "transfers:read transfers:write")))
			.exchange();

		assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("MISSING_PERMISSION");
		verifyNoInteractions(postingHistory);
	}

	/**
	 * Spring MVC answers HEAD with the GET handler, so a HEAD is a read of the history too and needs the same permission
	 * (posting-history.md Rule 3).
	 */
	@Test
	void refusesAHeadRequestWithoutThePermissionToReadAccounts() {
		UUID id = UUID.fromString("8a3d6f1c-2e9b-4c75-b0d4-6f2a9e5c1b83");
		// Anna's own account, so a HEAD that got past the check would answer 200, not 404.
		given(postingHistory.newestFirst(id, UUID.fromString(ANNA), Optional.empty(), 50)).willReturn(Optional.of(page()));

		MvcTestResult response = mvc.head().uri("/api/v1/accounts/{id}/postings", id)
			.with(jwt().jwt(token -> token.subject(ANNA).claim("scope", "transfers:read transfers:write")))
			.exchange();

		assertThat(response).hasStatus(403);
		verifyNoInteractions(postingHistory);
	}

	/**
	 * posting-history.md Rule 4: a page has the size asked for, and its cursor, sent back as it was given, asks for the
	 * page after it. The last page gives none (Q7).
	 */
	@Test
	void givesACursorThatLeadsToTheNextPage() {
		UUID id = UUID.fromString("1f6b8d2e-7c3a-4d95-8e40-a2c9f5b7d316");
		PostingLine p2 = transferLine(id, "d2b7f4a9-5e1c-4836-9a0d-3c8e6f1b7a52", -1000L, 9000L);
		PostingLine p1 = transferLine(id, "a9c3e5f1-8b2d-4704-b6e8-5d1f7a3c9b20", 10000L, 10000L);
		HistoryCursor afterP2 = new HistoryCursor(id, p2.entryId());
		given(postingHistory.newestFirst(id, UUID.fromString(ANNA), Optional.empty(), 1))
			.willReturn(Optional.of(new HistoryPage(List.of(p2), Optional.of(afterP2))));
		given(postingHistory.newestFirst(id, UUID.fromString(ANNA), Optional.of(afterP2), 1))
			.willReturn(Optional.of(page(p1)));

		MvcTestResult first = mvc.get().uri("/api/v1/accounts/{id}/postings", id)
			.param("limit", "1")
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(first).hasStatus(200);
		assertThat(first).bodyJson().extractingPath("$.items[0].balanceAfterMinor").isEqualTo(9000);
		String[] cursor = new String[1];
		assertThat(first).bodyJson().extractingPath("$.nextCursor").asString().isNotBlank().satisfies(c -> cursor[0] = c);
		MvcTestResult next = mvc.get().uri("/api/v1/accounts/{id}/postings", id)
			.param("limit", "1")
			.param("cursor", cursor[0])
			.with(signedInAs(ANNA))
			.exchange();
		assertThat(next).hasStatus(200);
		assertThat(next).bodyJson().extractingPath("$.items[0].balanceAfterMinor").isEqualTo(10000);
		assertThat(next).bodyJson().doesNotHavePath("$.nextCursor");
	}

	/** posting-history.md Rule 4: a page has 1 to 100 lines (Q6). Just outside is an invalid request, and nothing is read. */
	@ParameterizedTest(name = "{0} per page")
	@ValueSource(strings = { "0", "101" })
	void refusesAPageSizeOutsideOneToAHundred(String limit) {
		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", "7e2c9a4d-3f8b-4160-95d7-b1a6e0c8f342")
			.param("limit", limit)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(postingHistory);
	}

	/** posting-history.md Rule 4: a cursor that is not one this service gave is an invalid request, and nothing is read. */
	@ParameterizedTest(name = "{0}: {1}")
	@CsvSource(delimiter = '|', textBlock = """
			# what is wrong           | cursor
			not two ids               | not-a-cursor
			not base64                | !!!
			empty                     | ''
			one id, not two           | N2UyYzlhNGQtM2Y4Yi00MTYwLTk1ZDctYjFhNmUwYzhmMzQy
			ids not written in full   | MS0xLTEtMS0xOjItMi0yLTItMg
			""")
	void refusesACursorThisServiceDidNotGive(String whatIsWrong, String cursor) {
		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", "7e2c9a4d-3f8b-4160-95d7-b1a6e0c8f342")
			.param("cursor", cursor)
			.with(signedInAs(ANNA))
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(postingHistory);
	}

	private static PostingLine transferLine(UUID accountId, String entryId, long amountMinor, long balanceAfterMinor) {
		return new PostingLine(UUID.fromString(entryId), Instant.parse("2026-12-22T10:15:30Z"),
				new BookingSource("transfers-service", "T1", BookingKind.TRANSFER), new BookedPosting(
						new Posting(accountId, new Money(amountMinor, Currency.EUR)), new Money(balanceAfterMinor, Currency.EUR)));
	}

	/** One page with these lines and no next page. */
	private static HistoryPage page(PostingLine... lines) {
		return new HistoryPage(List.of(lines), Optional.empty());
	}

	private static JwtRequestPostProcessor signedInAs(String customerId) {
		return jwt().jwt(token -> token.subject(customerId).claim("scope", "accounts:read accounts:write"));
	}

}
