package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;

public interface BookJournalEntryUseCase {

	/**
	 * Books {@code entry} for {@code booker}, if they may book it (book-journal-entry.md Rules 6 and 7), at most once for
	 * the caller's request {@code source} (Rule 5): all or nothing, with each posting's balance after it. A repeated
	 * request gets the first entry again, as {@link BookingResult.Replayed}.
	 */
	BookingResult book(JournalEntry entry, BookingSource source, Booker booker);

}
