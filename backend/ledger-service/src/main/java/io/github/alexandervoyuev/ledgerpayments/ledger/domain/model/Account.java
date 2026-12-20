package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A bucket of value in exactly one currency, the currency of its balance. It belongs to the customer who opened it,
 * named by their permanent customer id. A customer's default account in a currency is where money sent to them by
 * name or email arrives.
 */
public record Account(UUID id, UUID ownerId, Money balance, boolean isDefault, Instant openedAt, AccountStatus status) {

	public Account {
		Objects.requireNonNull(ownerId, "An account must have an owner");
	}

	/** An open account. */
	public Account(UUID id, UUID ownerId, Money balance, boolean isDefault, Instant openedAt) {
		this(id, ownerId, balance, isDefault, openedAt, new AccountStatus.Open());
	}

	/**
	 * Opens account {@code id} {@code at} that time, for a customer who already holds {@code openInCurrency} open
	 * accounts in {@code currency}. Their first open account in a currency becomes their default there.
	 */
	public static Account open(UUID id, UUID ownerId, Currency currency, long openInCurrency, Instant at) {
		return opened(id, ownerId, currency, openInCurrency == 0, at);
	}

	/** Account {@code id} as it was when it was opened: with a zero balance, because opening moves no money. */
	public static Account opened(UUID id, UUID ownerId, Currency currency, boolean isDefault, Instant openedAt) {
		return new Account(id, ownerId, new Money(0, currency), isDefault, openedAt);
	}

	/**
	 * This account, closed {@code at} that time. Closing moves no money, so only an empty account closes. A closed
	 * account is never the customer's default.
	 */
	public Account close(Instant at) {
		if (status instanceof AccountStatus.Closed) {
			throw new AccountClosedException(id);
		}
		if (balance.amountMinor() != 0) {
			throw new AccountNotEmptyException(id);
		}
		return new Account(id, ownerId, balance, false, openedAt, new AccountStatus.Closed(at));
	}

	/** This account as the customer's default in its currency, where money sent to them by name or email arrives. */
	public Account becomeDefault() {
		return new Account(id, ownerId, balance, true, openedAt, status);
	}

	public boolean isOwnedBy(UUID customerId) {
		return ownerId.equals(customerId);
	}

}
