package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/** An account closes only at a zero balance; the customer empties it first. */
public class AccountNotEmptyException extends RuntimeException {

	public AccountNotEmptyException(UUID id) {
		super("Account " + id + " is not empty");
	}

}
