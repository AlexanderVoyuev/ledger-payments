package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.FindCustomerAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FindCustomerAccountService implements FindCustomerAccountUseCase {

	private final AccountRepository accounts;

	FindCustomerAccountService(AccountRepository accounts) {
		this.accounts = accounts;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<Account> find(UUID id) {
		return accounts.findById(id);
	}

}
