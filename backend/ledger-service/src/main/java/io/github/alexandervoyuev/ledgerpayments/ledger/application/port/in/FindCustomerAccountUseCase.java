package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

/**
 * For a trusted service only: it finds any customer's account, whoever asks. A customer reads an account through
 * {@link GetAccountUseCase}, which shows it only to its owner.
 */
public interface FindCustomerAccountUseCase {

	/** Empty when there is no such account, or it is one of the bank's own: the two look the same. */
	Optional<Account> find(UUID id);

}
