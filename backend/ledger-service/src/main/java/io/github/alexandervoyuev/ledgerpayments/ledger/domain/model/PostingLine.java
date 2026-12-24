package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** One line of an account's posting history: the posting, and the booking that made it (posting-history.md Rule 2). */
public record PostingLine(UUID entryId, Instant bookedAt, BookingSource source, BookedPosting posting) {

	/**
	 * The transfer id on a transfer's line and on its reversal's (reverse-journal-entry.md Q5); none on a first-money
	 * line, whose caller's id is the officer's internal key (Q4). No default: a new kind must decide what its line shows.
	 */
	public Optional<String> transferId() {
		return switch (source.kind()) {
			case TRANSFER, REVERSAL -> Optional.of(source.callerId());
			case FIRST_MONEY -> Optional.empty();
		};
	}

}
