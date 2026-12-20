package io.github.alexandervoyuev.ledgerpayments.ledger.domain.service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

/**
 * Where money sent to a customer by name or email arrives when their default account closes: the open account in its
 * currency opened earliest (close-account.md Rule 6).
 */
public final class DefaultAccount {

	private DefaultAccount() {
	}

	/**
	 * Two accounts opened at the same time are ordered by id, so the choice never depends on the order of the list. Ids
	 * are compared as PostgreSQL sorts them, by their text; {@code UUID.compareTo} compares signed numbers and would
	 * order some ids differently.
	 */
	private static final Comparator<Account> OPENED_FIRST = Comparator.comparing(Account::openedAt)
		.thenComparing(account -> account.id().toString());

	/** The account to become the default, among the customer's accounts {@code stillOpen} in the currency. */
	public static Optional<Account> successor(List<Account> stillOpen) {
		return stillOpen.stream().min(OPENED_FIRST);
	}

}
