package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/**
 * A posting to an account that does not exist: "account not found" (book-journal-entry.md Rule 2). A business rejection
 * of the booking (Q18), unlike {@link AccountNotFoundException}, which says the account asked for is not there.
 */
public class UnknownAccountException extends RuntimeException {

	public UnknownAccountException(UUID accountId) {
		super("Account " + accountId + " was not found");
	}

}
