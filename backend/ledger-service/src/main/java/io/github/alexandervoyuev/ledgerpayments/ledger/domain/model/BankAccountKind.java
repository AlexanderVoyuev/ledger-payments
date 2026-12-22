package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/**
 * The kinds of account the bank holds itself, which no customer owns (book-journal-entry.md Q5, ADR 8). FX and SUSPENSE
 * come with the stories that create them.
 */
public enum BankAccountKind {

	/** The bank's link to the outside world; it may go below zero. */
	SETTLEMENT,

	/** Where fees are booked, spread over sub-accounts; it never goes below zero. */
	FEE

}
