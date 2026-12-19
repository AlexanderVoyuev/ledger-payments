package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AccountPersistenceAdapter implements AccountRepository {

	private final AccountJpaRepository accounts;

	private final JdbcClient jdbc;

	AccountPersistenceAdapter(AccountJpaRepository accounts, JdbcClient jdbc) {
		this.accounts = accounts;
		this.jdbc = jdbc;
	}

	@Override
	public void save(Account account) {
		accounts.save(new AccountEntity(account));
	}

	@Override
	public Optional<Account> findById(UUID id) {
		return accounts.findById(id).map(AccountEntity::toDomain);
	}

	/**
	 * A transaction-level advisory lock on the customer and currency: there is no row to lock for an account not yet
	 * opened. Read committed counts again after the wait, so it sees the account the other transaction opened
	 * (ADR 4).
	 */
	@Override
	public long lockAndCountOpen(UUID ownerId, Currency currency) {
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
			.param("lockKey", "account-limit:" + ownerId + ":" + currency.name())
			.query()
			.singleValue();
		return accounts.countByOwnerIdAndCurrency(ownerId, currency);
	}

}
