package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class GetAccountService implements GetAccountUseCase {

	private final AccountRepository accounts;

	GetAccountService(AccountRepository accounts) {
		this.accounts = accounts;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<Account> get(UUID id, UUID customerId) {
		return accounts.findById(id).filter(account -> account.isOwnedBy(customerId));
	}

}
