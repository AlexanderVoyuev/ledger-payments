package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/** A posting would take an account below zero that may not go there: "insufficient funds" (book-journal-entry.md Rule 3). */
public class InsufficientFundsException extends RuntimeException {

	public InsufficientFundsException(UUID accountId, Money balance, Money debit) {
		super("Account " + accountId + " holds " + balance.amountMinor() + " " + balance.currency() + ", less than the "
				+ Math.negateExact(debit.amountMinor()) + " it is debited");
	}

}
