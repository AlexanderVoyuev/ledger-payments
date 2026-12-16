package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import org.springframework.stereotype.Repository;

@Repository
class AccountPersistenceAdapter implements AccountRepository {

	private final AccountJpaRepository accounts;

	AccountPersistenceAdapter(AccountJpaRepository accounts) {
		this.accounts = accounts;
	}

	@Override
	public void save(Account account) {
		accounts.save(new AccountEntity(account));
	}

	@Override
	public Optional<Account> findById(UUID id) {
		return accounts.findById(id).map(AccountEntity::toDomain);
	}

}
