package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.BankAccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AccountPersistenceAdapter implements AccountRepository, BankAccountRepository {

	private final AccountJpaRepository accounts;

	private final JdbcClient jdbc;

	private final EntityManager entityManager;

	AccountPersistenceAdapter(AccountJpaRepository accounts, JdbcClient jdbc, EntityManager entityManager) {
		this.accounts = accounts;
		this.jdbc = jdbc;
		this.entityManager = entityManager;
	}

	@Override
	public void save(Account account) {
		accounts.saveAndFlush(new AccountEntity(account));
	}

	/**
	 * Forgets the entity once it is read, so a later query in the same transaction reads the row again. Otherwise it
	 * would get this copy back, even after a lock, and miss what another transaction committed meanwhile.
	 */
	@Override
	public Optional<Account> findById(UUID id) {
		return accounts.findByIdAndKind(id, AccountEntity.CUSTOMER).map(entity -> {
			entityManager.detach(entity);
			return entity.toDomain();
		});
	}

	/**
	 * A transaction-level advisory lock on the customer and currency: there is no row to lock for an account not yet
	 * opened. Read committed counts again after the wait, so it sees the account the other transaction opened
	 * (ADR 4).
	 */
	@Override
	public long lockAndCountOpen(UUID ownerId, Currency currency) {
		waitForOthersInCurrency(ownerId, currency);
		return accounts.countByOwnerIdAndCurrencyAndStatus(ownerId, currency, AccountEntity.OPEN);
	}

	/** The same wait as {@link #lockAndCountOpen}, then row locks ({@code SELECT … FOR UPDATE}) in id order. */
	@Override
	public List<Account> lockOpenInCurrency(UUID ownerId, Currency currency) {
		waitForOthersInCurrency(ownerId, currency);
		return accounts.findForUpdateInIdOrder(ownerId, currency, AccountEntity.OPEN)
			.stream()
			.map(AccountEntity::toDomain)
			.toList();
	}

	@Override
	public List<UUID> findBankAccountIds(BankAccountKind kind, Currency currency) {
		return accounts.findIdsByKindAndCurrency(kind.name(), currency);
	}

	@Override
	public Optional<Money> findBankAccountBalance(UUID id) {
		return jdbc.sql("SELECT balance_minor, currency FROM account WHERE id = :id AND kind <> 'CUSTOMER'")
			.param("id", id)
			.query((row, rowNumber) -> new Money(row.getLong("balance_minor"), Currency.valueOf(row.getString("currency"))))
			.optional();
	}

	private void waitForOthersInCurrency(UUID ownerId, Currency currency) {
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
			.param("lockKey", "account-limit:" + ownerId + ":" + currency.name())
			.query()
			.singleValue();
	}

}
