package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** A posting as it was booked, with its account's balance right after it (book-journal-entry.md Rule 4). */
public record BookedPosting(Posting posting, Money balanceAfter) {
}
