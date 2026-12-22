package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** The cursor is not one the history read gave (posting-history.md Rule 4, Q8). */
public class InvalidCursorException extends RuntimeException {

	public InvalidCursorException() {
		super("The cursor is not one this history gave");
	}

}
