package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/** A posting in another currency than its account's: "currency mismatch" (book-journal-entry.md Rule 2). */
public class CurrencyMismatchException extends RuntimeException {

	public CurrencyMismatchException(UUID accountId, Currency accountCurrency, Currency postingCurrency) {
		super("Account " + accountId + " is in " + accountCurrency + ", not " + postingCurrency);
	}

}
