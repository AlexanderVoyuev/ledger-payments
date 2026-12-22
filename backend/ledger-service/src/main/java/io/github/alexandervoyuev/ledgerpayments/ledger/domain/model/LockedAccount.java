package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** An account as a booking reads it under its lock: what it holds, what it is for, and whether it is still open. */
public record LockedAccount(Money balance, AccountKind kind, AccountStatus status) {

	/** An open account. */
	public LockedAccount(Money balance, AccountKind kind) {
		this(balance, kind, new AccountStatus.Open());
	}

}
