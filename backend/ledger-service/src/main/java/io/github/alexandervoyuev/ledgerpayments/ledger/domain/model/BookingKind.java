package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/**
 * What a booking is for, and who may book it (book-journal-entry.md Q21). A caller's id may be booked once for each kind
 * (Q9), so each kind belongs to one booker: a service can never book one transfer twice under two kinds. A service's second
 * kind, the reversal, is never booked from postings a caller sends, only as the mirror of its transfer
 * (reverse-journal-entry.md Q1).
 */
public enum BookingKind {

	TRANSFER(Booker.SERVICE, "Only a service books a transfer"),

	FIRST_MONEY(Booker.OFFICER, "Only a bank officer books the first money"),

	REVERSAL(Booker.SERVICE, "Only a service reverses a transfer");

	private final Booker bookedBy;

	private final String refusal;

	BookingKind(Booker bookedBy, String refusal) {
		this.bookedBy = bookedBy;
		this.refusal = refusal;
	}

	/** Refuses as "missing permission" a {@code booker} who may not book this kind. */
	public void checkBookedBy(Booker booker) {
		if (booker != bookedBy) {
			throw new MissingPermissionException(refusal);
		}
	}

}
