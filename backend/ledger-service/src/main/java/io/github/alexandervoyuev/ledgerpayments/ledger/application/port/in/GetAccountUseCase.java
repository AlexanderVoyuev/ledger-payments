package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

public interface GetAccountUseCase {

	/** Empty when there is no such account, or it belongs to another customer: the two look the same. */
	Optional<Account> get(UUID id, UUID customerId);

}
