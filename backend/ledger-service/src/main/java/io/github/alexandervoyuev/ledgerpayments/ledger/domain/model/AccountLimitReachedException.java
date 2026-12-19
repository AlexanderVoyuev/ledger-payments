package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** The customer already holds as many open accounts in the currency as they may. */
public class AccountLimitReachedException extends RuntimeException {

	public AccountLimitReachedException(Currency currency, int limit) {
		super("A customer may hold at most " + limit + " open " + currency + " accounts");
	}

}
