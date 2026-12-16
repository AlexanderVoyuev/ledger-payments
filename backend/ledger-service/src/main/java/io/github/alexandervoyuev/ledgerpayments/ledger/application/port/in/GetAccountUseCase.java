package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

public interface GetAccountUseCase {

	Optional<Account> get(UUID id);

}
