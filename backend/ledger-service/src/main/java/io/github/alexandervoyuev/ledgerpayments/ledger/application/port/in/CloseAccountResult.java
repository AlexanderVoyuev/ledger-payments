package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

/**
 * The answer to a request to close an account: the account closed now, or the first answer again for a repeated
 * request key.
 */
public sealed interface CloseAccountResult {

	Account account();

	record Closed(Account account) implements CloseAccountResult {
	}

	/** A retry: the account the first request with this key closed, closed for good. */
	record Replayed(Account account) implements CloseAccountResult {
	}

}
