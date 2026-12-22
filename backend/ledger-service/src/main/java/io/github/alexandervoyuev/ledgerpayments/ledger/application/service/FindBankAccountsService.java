package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.FindBankAccountsUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.BankAccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FindBankAccountsService implements FindBankAccountsUseCase {

	private final BankAccountRepository bankAccounts;

	FindBankAccountsService(BankAccountRepository bankAccounts) {
		this.bankAccounts = bankAccounts;
	}

	@Override
	@Transactional(readOnly = true)
	public List<UUID> findIds(BankAccountKind kind, Currency currency) {
		return bankAccounts.findBankAccountIds(kind, currency);
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<Money> findBalance(UUID id) {
		return bankAccounts.findBankAccountBalance(id);
	}

}
