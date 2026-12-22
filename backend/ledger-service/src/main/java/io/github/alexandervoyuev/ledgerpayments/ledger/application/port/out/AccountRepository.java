package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;

public interface AccountRepository {

	/**
	 * Stores a newly opened account, or a stored account's new status and whether it is the default. Balances change
	 * only through bookings, never here. Each account is written at once, so the writes reach the database in the order
	 * they are saved: at most one account per customer and currency may be the default at any moment.
	 */
	void save(Account account);

	/** A customer's account. The bank's own accounts (FEE, SETTLEMENT and the like) are never found here. */
	Optional<Account> findById(UUID id);

	/**
	 * How many open accounts the customer holds in {@code currency}, counted after waiting for any other transaction
	 * that is opening one for the same customer and currency; the wait lasts until this transaction ends. Closed accounts
	 * are not counted.
	 */
	long lockAndCountOpen(UUID ownerId, Currency currency);

	/**
	 * The customer's open accounts in {@code currency}, held until this transaction ends. Waits first for any other
	 * transaction that opens or closes one of them, as {@link #lockAndCountOpen} does, then locks them in account-id
	 * order, the order every booking uses, so the two never wait for each other in a circle.
	 */
	List<Account> lockOpenInCurrency(UUID ownerId, Currency currency);

}
