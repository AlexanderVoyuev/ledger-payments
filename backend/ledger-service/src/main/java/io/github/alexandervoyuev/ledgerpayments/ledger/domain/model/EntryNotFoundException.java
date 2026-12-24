package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** Nothing was booked for this caller, id and kind, so there is nothing to reverse (reverse-journal-entry.md Rule 6). */
public class EntryNotFoundException extends RuntimeException {

	public EntryNotFoundException(BookingSource source) {
		super("Nothing was booked for " + source.callerId());
	}

}
