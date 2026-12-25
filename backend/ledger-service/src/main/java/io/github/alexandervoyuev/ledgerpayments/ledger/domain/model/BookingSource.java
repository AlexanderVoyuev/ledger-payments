package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.Optional;

/**
 * Who asked for a booking, their own id for it, such as the transfer id, and its kind. A booking is unique by all three
 * (book-journal-entry.md Rule 5, Q9), and they are kept with the entry for as long as it exists.
 */
public record BookingSource(String caller, String callerId, BookingKind kind) {

	/**
	 * The transfer that was booked or reversed (reverse-journal-entry.md Q5); none for the first money, whose caller's id is
	 * the officer's internal key (posting-history.md Q4). No default: a new kind must decide what it shows.
	 */
	public Optional<String> transferId() {
		return switch (kind) {
			case TRANSFER, REVERSAL -> Optional.of(callerId);
			case FIRST_MONEY -> Optional.empty();
		};
	}

}
