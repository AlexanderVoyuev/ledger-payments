package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;

/** The answer to a request to book: a new entry, or the first answer again for a repeated request id (Rule 5). */
public sealed interface BookingResult {

	BookedEntry entry();

	record Booked(BookedEntry entry) implements BookingResult {
	}

	/** A retry: the entry the first request with this id booked, as it was then. Nothing is booked again. */
	record Replayed(BookedEntry entry) implements BookingResult {
	}

}
