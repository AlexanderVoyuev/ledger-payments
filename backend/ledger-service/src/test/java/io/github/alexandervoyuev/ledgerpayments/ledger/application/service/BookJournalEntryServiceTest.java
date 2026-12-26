package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.JournalRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.IdempotencyKeyReusedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.MissingPermissionException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import org.junit.jupiter.api.Test;

class BookJournalEntryServiceTest {

	private static final Instant BOOKED_AT = Instant.parse("2026-12-22T10:15:30Z");

	/** transfers-service's request to book its transfer T1. */
	private static final BookingSource T1 = new BookingSource("transfers-service", "T1", BookingKind.TRANSFER);

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43");

	private final InMemoryJournal journal = new InMemoryJournal();

	private final BookJournalEntryService service = new BookJournalEntryService(journal, (entry, source, accounts) -> {},
			Clock.fixed(BOOKED_AT, ZoneOffset.UTC));

	@Test
	void booksTheEntryOntoTheLockedBalancesAndSavesIt() {
		journal.holds(ANNA, new Money(5050, Currency.EUR));
		journal.holds(JOHN, new Money(0, Currency.EUR));

		BookedEntry booked = service.book(new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000))), T1, Booker.SERVICE)
			.entry();

		assertThat(booked.postings()).containsExactly(new BookedPosting(eur(ANNA, -5000), new Money(50, Currency.EUR)),
				new BookedPosting(eur(JOHN, 5000), new Money(5000, Currency.EUR)));
		assertThat(journal.locked()).containsExactlyInAnyOrder(ANNA, JOHN);
		assertThat(journal.saved()).containsExactly(booked);
	}

	/** The answer shows when the entry was booked (book-journal-entry.md Rule 4): the service's clock, when it books. */
	@Test
	void booksTheEntryAtTheTimeOnTheClock() {
		journal.holds(ANNA, new Money(5000, Currency.EUR));
		journal.holds(JOHN, new Money(0, Currency.EUR));

		BookedEntry booked = service.book(new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000))), T1, Booker.SERVICE)
			.entry();

		assertThat(booked.bookedAt()).isEqualTo(Instant.parse("2026-12-22T10:15:30Z"));
	}

	/**
	 * A clock can be finer than the database, which keeps microseconds. The entry is claimed, booked and answered at the
	 * time to the microsecond, so a retry that reads it back gets the same answer (book-journal-entry.md Rules 4 and 5).
	 */
	@Test
	void booksTheEntryAtTheTimeToTheMicrosecond() {
		journal.holds(ANNA, new Money(5000, Currency.EUR));
		journal.holds(JOHN, new Money(0, Currency.EUR));
		BookJournalEntryService nanosecondClock = new BookJournalEntryService(journal, (entry, source, accounts) -> {},
				Clock.fixed(Instant.parse("2026-12-22T10:15:30.123456789Z"), ZoneOffset.UTC));

		BookedEntry booked = nanosecondClock
			.book(new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000))), T1, Booker.SERVICE)
			.entry();

		assertThat(booked.bookedAt()).isEqualTo(Instant.parse("2026-12-22T10:15:30.123456Z"));
		assertThat(journal.claims()).containsExactly(new Claim(booked.id(), T1, Instant.parse("2026-12-22T10:15:30.123456Z")));
	}

	/**
	 * The booking claims the caller's request id before it locks or writes anything, so a retry finds the claim taken
	 * (book-journal-entry.md Rule 5, ADR 9). The entry is booked under the id and time it claimed.
	 */
	@Test
	void claimsTheCallersRequestIdBeforeItLocksTheAccounts() {
		journal.holds(ANNA, new Money(5000, Currency.EUR));
		journal.holds(JOHN, new Money(0, Currency.EUR));

		BookedEntry booked = service.book(new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000))), T1, Booker.SERVICE)
			.entry();

		assertThat(journal.calls()).containsExactly("claim T1", "lock", "save");
		assertThat(journal.claims()).containsExactly(new Claim(booked.id(), T1, booked.bookedAt()));
	}

	/**
	 * A retry of T1 (book-journal-entry.md Rule 5) finds its claim taken. It gets the entry the first request booked, as
	 * it was then, marked as a repeat, and locks and books nothing.
	 */
	@Test
	void answersARepeatedRequestWithTheEntryTheFirstRequestBooked() {
		journal.holds(ANNA, new Money(5000, Currency.EUR));
		journal.holds(JOHN, new Money(5000, Currency.EUR));
		BookedEntry first = new BookedEntry(UUID.fromString("0f6c3a1e-7b2d-4e95-a8c4-1d9e5b7f2a60"),
				Instant.parse("2026-12-19T08:00:00Z"),
				List.of(new BookedPosting(eur(ANNA, -5000), new Money(5000, Currency.EUR)),
						new BookedPosting(eur(JOHN, 5000), new Money(5000, Currency.EUR))));
		journal.booked(T1, first);

		BookingResult result = service.book(new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000))), T1,
				Booker.SERVICE);

		assertThat(result).isEqualTo(new BookingResult.Replayed(first));
		assertThat(journal.calls()).containsExactly("claim T1", "find T1");
		assertThat(journal.saved()).isEmpty();
	}

	/**
	 * T1 again, with other postings (book-journal-entry.md Rule 5): the id is already used for another booking, so the
	 * request is refused, and nothing is locked or booked.
	 */
	@Test
	void refusesARepeatedRequestIdWithOtherPostings() {
		journal.holds(ANNA, new Money(5050, Currency.EUR));
		journal.holds(JOHN, new Money(5050, Currency.EUR));
		journal.booked(T1, new BookedEntry(UUID.fromString("0f6c3a1e-7b2d-4e95-a8c4-1d9e5b7f2a60"),
				Instant.parse("2026-12-19T08:00:00Z"),
				List.of(new BookedPosting(eur(ANNA, -5050), new Money(5050, Currency.EUR)),
						new BookedPosting(eur(JOHN, 5050), new Money(5050, Currency.EUR)))));

		assertThatExceptionOfType(IdempotencyKeyReusedException.class).isThrownBy(
				() -> service.book(new JournalEntry(List.of(eur(ANNA, -2000), eur(JOHN, 2000))), T1, Booker.SERVICE));

		assertThat(journal.calls()).containsExactly("claim T1", "find T1");
		assertThat(journal.saved()).isEmpty();
	}

	/**
	 * A service asking for the officer's kind of booking (book-journal-entry.md Rule 7, Q21) is refused before its id is
	 * claimed, so nothing is locked, booked or remembered.
	 */
	@Test
	void refusesAKindItsBookerMayNotBookBeforeItClaimsTheId() {
		journal.holds(ANNA, new Money(5000, Currency.EUR));
		journal.holds(JOHN, new Money(0, Currency.EUR));
		BookingSource firstMoney = new BookingSource("transfers-service", "T1", BookingKind.FIRST_MONEY);

		assertThatExceptionOfType(MissingPermissionException.class).isThrownBy(() -> service
			.book(new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000))), firstMoney, Booker.SERVICE));

		assertThat(journal.calls()).isEmpty();
	}

	private static Posting eur(UUID accountId, long amountMinor) {
		return new Posting(accountId, new Money(amountMinor, Currency.EUR));
	}

	private record Claim(UUID entryId, BookingSource source, Instant bookedAt) {
	}

	private static final class InMemoryJournal implements JournalRepository {

		private final Map<UUID, LockedAccount> accounts = new HashMap<>();

		private final List<UUID> locked = new ArrayList<>();

		private final List<BookedEntry> saved = new ArrayList<>();

		private final List<Claim> claims = new ArrayList<>();

		private final List<String> calls = new ArrayList<>();

		private final Map<BookingSource, BookedEntry> booked = new HashMap<>();

		/** A customer's account holding {@code balance}. */
		void holds(UUID accountId, Money balance) {
			accounts.put(accountId, new LockedAccount(balance, AccountKind.CUSTOMER));
		}

		/** An entry an earlier request booked for {@code source}, so its id is claimed. */
		void booked(BookingSource source, BookedEntry entry) {
			booked.put(source, entry);
		}

		List<UUID> locked() {
			return locked;
		}

		List<BookedEntry> saved() {
			return saved;
		}

		List<Claim> claims() {
			return claims;
		}

		/** What the service asked, in order. */
		List<String> calls() {
			return calls;
		}

		@Override
		public Map<UUID, LockedAccount> lockAccounts(Collection<UUID> accountIds) {
			calls.add("lock");
			locked.addAll(accountIds);
			Map<UUID, LockedAccount> found = new HashMap<>();
			accountIds.forEach(id -> found.put(id, accounts.get(id)));
			return found;
		}

		@Override
		public boolean claim(UUID entryId, BookingSource source, Instant bookedAt) {
			calls.add("claim " + source.callerId());
			claims.add(new Claim(entryId, source, bookedAt));
			return !booked.containsKey(source);
		}

		@Override
		public BookedEntry findBooked(BookingSource source) {
			calls.add("find " + source.callerId());
			return booked.get(source);
		}

		@Override
		public void save(BookedEntry entry) {
			calls.add("save");
			saved.add(entry);
		}

	}

}
