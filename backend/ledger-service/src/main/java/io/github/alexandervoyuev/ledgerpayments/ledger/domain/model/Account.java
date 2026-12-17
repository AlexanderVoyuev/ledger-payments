package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.Objects;
import java.util.UUID;

/**
 * A bucket of value in exactly one currency, the currency of its balance. It belongs to the customer who opened it,
 * named by their permanent customer id.
 */
public record Account(UUID id, UUID ownerId, Money balance) {

	public Account {
		Objects.requireNonNull(ownerId, "An account must have an owner");
	}

	public static Account open(UUID ownerId, Currency currency) {
		return new Account(UUID.randomUUID(), ownerId, new Money(0, currency));
	}

	/** Always open: accounts cannot be closed yet. */
	public AccountStatus status() {
		return new AccountStatus.Open();
	}

	public boolean isOwnedBy(UUID customerId) {
		return ownerId.equals(customerId);
	}

}
