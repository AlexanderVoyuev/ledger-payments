package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

/** The answer to a request to open an account: a new account, or the first answer again for a repeated request key. */
public sealed interface OpenAccountResult {

	Account account();

	record Opened(Account account) implements OpenAccountResult {
	}

	/** A retry: the account the first request with this key opened, as it was then. */
	record Replayed(Account account) implements OpenAccountResult {
	}

}
