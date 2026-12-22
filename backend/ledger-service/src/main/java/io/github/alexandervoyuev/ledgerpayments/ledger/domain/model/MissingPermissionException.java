package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** The caller may book, but not this entry: "missing permission" (book-journal-entry.md Rule 7). Nothing is booked. */
public class MissingPermissionException extends RuntimeException {

	public MissingPermissionException(String message) {
		super(message);
	}

}
