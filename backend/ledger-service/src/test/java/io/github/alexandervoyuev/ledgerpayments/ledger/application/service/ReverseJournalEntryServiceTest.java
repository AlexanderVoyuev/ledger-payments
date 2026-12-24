package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.JournalRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import org.junit.jupiter.api.Test;

class ReverseJournalEntryServiceTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43");

	/**
	 * The caller only names its transfer (reverse-journal-entry.md Rule 1, Q1): the ledger finds the entry it booked and
	 * books the mirror, under the transfer's own id with the kind of a reversal (book-journal-entry.md Q9).
	 */
	@Test
	void booksTheMirrorOfTheCallersTransferUnderTheSameId() {
		BookedEntry transfer = new BookedEntry(UUID.fromString("0f6c3a1e-7b2d-4e95-a8c4-1d9e5b7f2a60"),
				Instant.parse("2026-12-22T08:00:00Z"),
				List.of(new BookedPosting(eur(ANNA, -5000), new Money(5000, Currency.EUR)),
						new BookedPosting(eur(JOHN, 5000), new Money(5000, Currency.EUR))));
		BookingResult answer = new BookingResult.Booked(new BookedEntry(
				UUID.fromString("c41d7e92-5a3f-4b86-9d20-8e6f1a7b3c05"), Instant.parse("2026-12-23T10:15:30Z"),
				List.of(new BookedPosting(eur(ANNA, 5000), new Money(10000, Currency.EUR)),
						new BookedPosting(eur(JOHN, -5000), new Money(0, Currency.EUR)))));
		List<Asked> asked = new ArrayList<>();
		ReverseJournalEntryService service = new ReverseJournalEntryService(
				new JournalWith(new BookingSource("transfers-service", "T1", BookingKind.TRANSFER), transfer),
				(entry, source, booker) -> {
					asked.add(new Asked(entry, source, booker));
					return answer;
				});

		BookingResult result = service.reverse("transfers-service", "T1");

		assertThat(result).isEqualTo(answer);
		assertThat(asked).containsExactly(new Asked(new JournalEntry(List.of(eur(ANNA, 5000), eur(JOHN, -5000))),
				new BookingSource("transfers-service", "T1", BookingKind.REVERSAL), Booker.SERVICE));
	}

	private static Posting eur(UUID accountId, long amountMinor) {
		return new Posting(accountId, new Money(amountMinor, Currency.EUR));
	}

	/** What the booking use case was asked to book. */
	private record Asked(JournalEntry entry, BookingSource source, Booker booker) {
	}

	/** A journal holding one entry, found only by the exact source that booked it. A reversal reads nothing else. */
	private record JournalWith(BookingSource bookedFor, BookedEntry entry) implements JournalRepository {

		@Override
		public BookedEntry findBooked(BookingSource source) {
			assertThat(source).isEqualTo(bookedFor);
			return entry;
		}

		@Override
		public Map<UUID, LockedAccount> lockAccounts(Collection<UUID> accountIds) {
			throw new UnsupportedOperationException();
		}

		@Override
		public boolean claim(UUID entryId, BookingSource source, Instant bookedAt) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void save(BookedEntry entry) {
			throw new UnsupportedOperationException();
		}

	}

}
