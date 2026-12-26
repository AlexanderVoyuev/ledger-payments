package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** One line of an account's posting history: the posting, and the booking that made it (posting-history.md Rule 2). */
public record PostingLine(UUID entryId, Instant bookedAt, BookingSource source, BookedPosting posting) {

	/** The transfer id on a transfer's line and on its reversal's; none on a first-money line (Q4). */
	public Optional<String> transferId() {
		return source.transferId();
	}

}
