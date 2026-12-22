package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.PostingHistoryRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryPage;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InvalidCursorException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.PostingLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GetPostingHistoryServiceTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private final InMemoryAccounts accounts = new InMemoryAccounts();

	private final InMemoryHistory history = new InMemoryHistory();

	private final GetPostingHistoryService service = new GetPostingHistoryService(accounts, history);

	/**
	 * The service reads one line further than the page, so only more postings give a next page: an exactly full last
	 * page has none (posting-history.md Rule 4, Q7).
	 */
	@ParameterizedTest(name = "3 postings, page of {0}: {1} shown, next page {2}")
	@CsvSource(delimiter = '|', textBlock = """
			# page size | lines shown | next page
			2           | 2           | after the second line
			# exactly full, and no more postings
			3           | 3           | none
			""")
	void readsOneLineFurtherThanThePageToTellWhetherThereAreMore(int size, int shown, String nextPage) {
		Account annas = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(annas);
		List<PostingLine> lines = List.of(line(annas.id(), 3), line(annas.id(), 2), line(annas.id(), 1));
		history.put(annas.id(), lines);

		Optional<HistoryPage> page = service.newestFirst(annas.id(), ANNA, Optional.empty(), size);

		assertThat(page).contains(new HistoryPage(lines.subList(0, shown), nextPage.equals("none") ? Optional.empty()
				: Optional.of(new HistoryCursor(annas.id(), lines.get(1).entryId()))));
	}

	/**
	 * A cursor belongs to the history that gave it (posting-history.md Rule 4, Q8). Both accounts are Anna's, so only the
	 * cursor is wrong.
	 */
	@Test
	void refusesACursorThatTheHistoryOfAnnasOtherAccountGave() {
		Account annas = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		Account other = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 1, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(annas);
		accounts.save(other);
		history.put(annas.id(), List.of(line(annas.id(), 1)));
		history.put(other.id(), List.of(line(other.id(), 3), line(other.id(), 2)));
		Optional<HistoryCursor> othersCursor = service.newestFirst(other.id(), ANNA, Optional.empty(), 1)
			.flatMap(HistoryPage::next);
		assertThat(othersCursor).contains(new HistoryCursor(other.id(), line(other.id(), 3).entryId()));

		assertThatExceptionOfType(InvalidCursorException.class)
			.isThrownBy(() -> service.newestFirst(annas.id(), ANNA, othersCursor, 1));
	}

	/**
	 * Another customer's account is not found, whatever the cursor (posting-history.md Rule 3): "invalid cursor" would tell
	 * John that Anna's account exists.
	 */
	@Test
	void doesNotFindAnotherCustomersAccountEvenWithACursorFromTheReadersOwnHistory() {
		UUID john = UUID.fromString("b4e7a2c9-6d1f-4385-8b0a-5f9c3e7d1a62");
		Account annas = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		Account johns = Account.open(UUID.randomUUID(), john, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(annas);
		accounts.save(johns);
		history.put(annas.id(), List.of(line(annas.id(), 1)));
		HistoryCursor johnsCursor = new HistoryCursor(johns.id(), line(johns.id(), 2).entryId());

		assertThat(service.newestFirst(annas.id(), john, Optional.of(johnsCursor), 1)).isEmpty();
	}

	/** The n-th posting on the account, in an entry of its own. */
	private static PostingLine line(UUID accountId, int n) {
		return new PostingLine(UUID.nameUUIDFromBytes(("entry-" + n).getBytes()), Instant.parse("2026-12-22T10:15:30Z"),
				new BookingSource("transfers-service", "T" + n, BookingKind.TRANSFER),
				new BookedPosting(new Posting(accountId, new Money(-100, Currency.EUR)), new Money(1000, Currency.EUR)));
	}

	/** Stands in for the database's accounts; the history only needs to find one. */
	private static final class InMemoryAccounts implements AccountRepository {

		private final Map<UUID, Account> accounts = new HashMap<>();

		@Override
		public void save(Account account) {
			accounts.put(account.id(), account);
		}

		@Override
		public Optional<Account> findById(UUID id) {
			return Optional.ofNullable(accounts.get(id));
		}

		@Override
		public long lockAndCountOpen(UUID ownerId, Currency currency) {
			throw new UnsupportedOperationException("Reading a history counts no accounts");
		}

		@Override
		public List<Account> lockOpenInCurrency(UUID ownerId, Currency currency) {
			throw new UnsupportedOperationException("Reading a history locks no accounts");
		}

	}

	/** Each account's postings, newest first. Gives at most the lines asked for, as the database query does. */
	private static final class InMemoryHistory implements PostingHistoryRepository {

		private final Map<UUID, List<PostingLine>> lines = new HashMap<>();

		void put(UUID accountId, List<PostingLine> newestFirst) {
			lines.put(accountId, newestFirst);
		}

		@Override
		public List<PostingLine> findNewestFirst(UUID accountId, Optional<HistoryCursor> after, int limit) {
			List<PostingLine> all = lines.getOrDefault(accountId, List.of());
			return all.subList(0, Math.min(limit, all.size()));
		}

	}

}
