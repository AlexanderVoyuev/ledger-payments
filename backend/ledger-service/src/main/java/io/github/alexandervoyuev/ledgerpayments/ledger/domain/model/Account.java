package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.Objects;
import java.util.UUID;

/**
 * A bucket of value in exactly one currency, the currency of its balance. It belongs to the customer who opened it,
 * named by their permanent customer id. A customer's default account in a currency is where money sent to them by
 * name or email arrives.
 */
public record Account(UUID id, UUID ownerId, Money balance, boolean isDefault) {

	public Account {
		Objects.requireNonNull(ownerId, "An account must have an owner");
	}

	/**
	 * Opens account {@code id} for a customer who already holds {@code openInCurrency} open accounts in
	 * {@code currency}. Their first account in a currency becomes their default there.
	 */
	public static Account open(UUID id, UUID ownerId, Currency currency, long openInCurrency) {
		return opened(id, ownerId, currency, openInCurrency == 0);
	}

	/** Account {@code id} as it was when it was opened: with a zero balance, because opening moves no money. */
	public static Account opened(UUID id, UUID ownerId, Currency currency, boolean isDefault) {
		return new Account(id, ownerId, new Money(0, currency), isDefault);
	}

	/** Always open: accounts cannot be closed yet. */
	public AccountStatus status() {
		return new AccountStatus.Open();
	}

	public boolean isOwnedBy(UUID customerId) {
		return ownerId.equals(customerId);
	}

}
