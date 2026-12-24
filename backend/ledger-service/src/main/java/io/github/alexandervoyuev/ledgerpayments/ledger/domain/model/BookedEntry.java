package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A journal entry as it was booked. It is never changed: a correction is a new entry. */
public record BookedEntry(UUID id, Instant bookedAt, List<BookedPosting> postings) {

	/**
	 * This entry again, for a repeat of the request that booked it (book-journal-entry.md Rule 5). A request with other
	 * postings is another request with the same id, and is refused.
	 */
	public BookedEntry answerRepeat(JournalEntry requested) {
		if (!postings.stream().map(BookedPosting::posting).toList().equals(requested.postings())) {
			throw new IdempotencyKeyReusedException();
		}
		return this;
	}

	/**
	 * The entry that reverses this one: every posting on the same account with the opposite amount, the fee included
	 * (reverse-journal-entry.md Rule 1, Q2).
	 */
	public JournalEntry mirror() {
		return new JournalEntry(postings.stream().map(booked -> booked.posting().opposite()).toList());
	}

}
