package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;

public interface AccountRepository {

	/** Stores a newly opened account. Balances change only through bookings, never here. */
	void save(Account account);

	Optional<Account> findById(UUID id);

	/**
	 * How many open accounts the customer holds in {@code currency}, counted after waiting for any other transaction
	 * that is opening one for the same customer and currency; the wait lasts until this transaction ends. Accounts
	 * cannot be closed yet, so all are open.
	 */
	long lockAndCountOpen(UUID ownerId, Currency currency);

}
