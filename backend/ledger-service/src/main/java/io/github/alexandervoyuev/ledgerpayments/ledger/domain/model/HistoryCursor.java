package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/**
 * Where the next page of an account's history starts: after the posting of {@code entryId} on {@code accountId}. An
 * entry has one posting per account (book-journal-entry.md Q3), so the two name exactly one posting.
 */
public record HistoryCursor(UUID accountId, UUID entryId) {

	/** Refuses to continue another account's history: a cursor belongs to the history that gave it (Q8). */
	public void checkGivenBy(UUID historyAccountId) {
		if (!accountId.equals(historyAccountId)) {
			throw new InvalidCursorException();
		}
	}

}
