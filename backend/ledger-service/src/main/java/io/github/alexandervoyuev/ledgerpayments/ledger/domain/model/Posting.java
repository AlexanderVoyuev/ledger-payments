package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.UUID;

/** One signed amount on one account inside a journal entry: negative takes money out, positive puts it in. */
public record Posting(UUID accountId, Money amount) {

	/** 1,000,000,000.00 in minor units: EUR and USD both have two decimals (book-journal-entry.md Q14). */
	private static final long LARGEST_MINOR = 100_000_000_000L;

	public boolean movesMoney() {
		return amount.amountMinor() != 0;
	}

	/** Its account's balance once this posting is booked onto {@code balanceBefore}. */
	public Money balanceAfter(Money balanceBefore) {
		return new Money(Math.addExact(balanceBefore.amountMinor(), amount.amountMinor()), amount.currency());
	}

	/** Moves the same amount on the same account the other way. */
	Posting opposite() {
		return new Posting(accountId, new Money(Math.negateExact(amount.amountMinor()), amount.currency()));
	}

	/** Compares both ends, not {@code Math.abs}, whose answer for the smallest {@code long} is still negative. */
	public boolean movesAtMostTheCap() {
		return -LARGEST_MINOR <= amount.amountMinor() && amount.amountMinor() <= LARGEST_MINOR;
	}

}
