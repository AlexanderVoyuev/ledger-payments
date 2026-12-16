package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

public interface AccountRepository {

	/** Stores a newly opened account. Balances change only through bookings, never here. */
	void save(Account account);

	Optional<Account> findById(UUID id);

}
