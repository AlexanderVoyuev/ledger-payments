package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/** A bucket of value in exactly one currency, the currency of its balance. */
public record Account(UUID id, Money balance) {

	public static Account open(Currency currency) {
		return new Account(UUID.randomUUID(), new Money(0, currency));
	}

	/** Always open: accounts cannot be closed yet. */
	public AccountStatus status() {
		return new AccountStatus.Open();
	}

}
