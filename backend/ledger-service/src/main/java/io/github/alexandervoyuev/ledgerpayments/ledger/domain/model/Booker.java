package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** Who asks for a booking (book-journal-entry.md Rules 6 and 7). */
public enum Booker {

	/** A service with the permission to book, such as {@code transfers-service}. */
	SERVICE,

	/** A bank officer with the admin permission, who puts money in or takes it back through SETTLEMENT. */
	OFFICER

}
