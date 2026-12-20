package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/** A closed account is final: it never closes again, and no booking may touch it. */
public class AccountClosedException extends RuntimeException {

	public AccountClosedException(UUID id) {
		super("Account " + id + " is closed");
	}

}
