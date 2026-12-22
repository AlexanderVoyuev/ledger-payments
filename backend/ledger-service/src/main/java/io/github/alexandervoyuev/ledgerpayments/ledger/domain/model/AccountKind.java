package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** What an account is for (book-journal-entry.md Q5). FX and SUSPENSE come with the stories that create them. */
public enum AccountKind {

	CUSTOMER, FEE, SETTLEMENT;

	/**
	 * Whether a balance of this kind may go below zero (Rule 3, Q6). SETTLEMENT is the bank's link to the outside world,
	 * so funding a customer takes it below zero; CUSTOMER and FEE never go there.
	 */
	public boolean mayGoBelowZero() {
		return switch (this) {
			case CUSTOMER, FEE -> false;
			case SETTLEMENT -> true;
		};
	}

}
