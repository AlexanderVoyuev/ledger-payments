package io.github.alexandervoyuev.ledgerpayments.ledger.domain.service;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountLimitReachedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;

/** How many open accounts a customer may hold in one currency: the default limit, 5. */
public final class AccountLimit {

	private static final int PER_CURRENCY = 5;

	private AccountLimit() {
	}

	/** Refuses another account in {@code currency} when the customer already holds the limit there. */
	public static void allowAnother(Currency currency, long openInCurrency) {
		if (openInCurrency >= PER_CURRENCY) {
			throw new AccountLimitReachedException(currency, PER_CURRENCY);
		}
	}

}
