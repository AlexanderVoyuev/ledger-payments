package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

public class AccountNotFoundException extends RuntimeException {

	public AccountNotFoundException(UUID id) {
		super("Account " + id + " was not found");
	}

}
