package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OpenAccountService implements OpenAccountUseCase {

	private final AccountRepository accounts;

	OpenAccountService(AccountRepository accounts) {
		this.accounts = accounts;
	}

	@Override
	@Transactional
	public Account open(UUID ownerId, Currency currency) {
		Account account = Account.open(ownerId, currency);
		accounts.save(account);
		return account;
	}

}
