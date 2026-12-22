package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@DataJpaTest
@Import({ TestcontainersConfiguration.class, AccountPersistenceAdapter.class })
@ExtendWith(LedgerInvariants.class)
class AccountPersistenceAdapterTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private final AccountPersistenceAdapter accounts;

	private final TestEntityManager entityManager;

	private final TransactionTemplate transactions;

	private final PlatformTransactionManager transactionManager;

	private final JdbcClient jdbc;

	AccountPersistenceAdapterTest(@Autowired AccountPersistenceAdapter accounts,
			@Autowired TestEntityManager entityManager, @Autowired PlatformTransactionManager transactionManager,
			@Autowired JdbcClient jdbc) {
		this.accounts = accounts;
		this.entityManager = entityManager;
		this.transactions = new TransactionTemplate(transactionManager);
		this.transactionManager = transactionManager;
		this.jdbc = jdbc;
	}

	@Test
	void readsBackAnOpenedAccountWithAZeroBalance() {
		Account opened = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));

		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(opened.id())).hasValueSatisfying(account -> {
			assertThat(account.id()).isEqualTo(opened.id());
			assertThat(account.balance()).isEqualTo(new Money(0L, Currency.EUR));
		});
	}

	/** A customer's read never finds the bank's own accounts, which have no owner (ADR 8): "account not found". */
	@Test
	void findsNoBankAccount() {
		UUID settlement = jdbc.sql("SELECT id FROM account WHERE kind = 'SETTLEMENT' AND currency = 'EUR'")
			.query(UUID.class)
			.single();

		assertThat(accounts.findById(settlement)).isEmpty();
	}

	/**
	 * Callers find the bank's own accounts by kind and currency (book-journal-entry.md Q5): the migration creates 8 FEE
	 * sub-accounts per currency. A customer's account is never among them, even in the same currency.
	 */
	@Test
	void findsTheBanksAccountsOfAKindInACurrency() {
		accounts.save(Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-21T09:00:00Z")));
		entityManager.flush();
		entityManager.clear();

		List<UUID> fees = accounts.findBankAccountIds(BankAccountKind.FEE, Currency.EUR);

		assertThat(fees).hasSize(8).doesNotHaveDuplicates();
		assertThat(fees).allSatisfy(id -> assertThat(jdbc.sql("SELECT kind, currency FROM account WHERE id = :id")
			.param("id", id)
			.query()
			.singleRow()).containsExactlyInAnyOrderEntriesOf(Map.of("kind", "FEE", "currency", "EUR")));
	}

	/** A service reads what a bank account holds, for example a fee sub-account after a booking. */
	@Test
	void readsTheBalanceOfABankAccount() {
		UUID fee = jdbc.sql("SELECT id FROM account WHERE kind = 'FEE' AND currency = 'EUR' LIMIT 1")
			.query(UUID.class)
			.single();
		// Rolled back with the test, so no balance without postings stays behind.
		jdbc.sql("UPDATE account SET balance_minor = 50 WHERE id = :id").param("id", fee).update();

		assertThat(accounts.findBankAccountBalance(fee)).contains(new Money(50, Currency.EUR));
	}

	/** A customer's account is not the bank's: a service reading bank accounts never sees what a customer holds. */
	@Test
	void readsNoBalanceOfACustomersAccountAsABankAccount() {
		Account opened = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-21T09:00:00Z"));
		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findBankAccountBalance(opened.id())).isEmpty();
	}

	@Test
	void neverChangesTheCurrencyOfAStoredAccount() {
		Account opened = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		accounts.save(new Account(opened.id(), ANNA, new Money(0L, Currency.USD), true, Instant.parse("2026-12-20T09:00:00Z")));
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(opened.id())).contains(new Account(opened.id(), ANNA, new Money(0L, Currency.EUR), true, Instant.parse("2026-12-20T09:00:00Z")));
	}

	@Test
	void readsBackAClosedAccountAsClosed() {
		Account opened = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		accounts.save(opened.close(Instant.parse("2026-12-20T14:30:00Z")));
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(opened.id())).hasValueSatisfying(account -> {
			assertThat(account.status()).isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z")));
			assertThat(account.balance()).isEqualTo(new Money(0L, Currency.EUR));
		});
	}

	@Test
	void storesThatAClosedAccountIsNoLongerTheDefault() {
		UUID owner = UUID.randomUUID();
		Account firstInEur = Account.open(UUID.randomUUID(), owner, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(firstInEur);
		entityManager.flush();
		entityManager.clear();

		accounts.save(firstInEur.close(Instant.parse("2026-12-20T14:30:00Z")));
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(firstInEur.id()))
			.hasValueSatisfying(account -> assertThat(account.isDefault()).isFalse());
	}

	/** Rule 6 needs it: when the default closes, the open account opened earliest becomes the default. */
	@Test
	void readsBackWhenAnAccountOpened() {
		Account opened = Account.open(UUID.randomUUID(), UUID.randomUUID(), Currency.EUR, 0,
				Instant.parse("2026-12-20T09:15:00.123456Z"));
		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(opened.id())).hasValueSatisfying(
				account -> assertThat(account.openedAt()).isEqualTo(Instant.parse("2026-12-20T09:15:00.123456Z")));
	}

	@Test
	void countsOnlyTheOpenAccountsOfACustomerInACurrency() {
		UUID owner = UUID.randomUUID();
		Account first = Account.open(UUID.randomUUID(), owner, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(first);
		accounts.save(Account.open(UUID.randomUUID(), owner, Currency.EUR, 1, Instant.parse("2026-12-20T09:00:00Z")));
		entityManager.flush();
		accounts.save(first.close(Instant.parse("2026-12-20T14:30:00Z")));
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.lockAndCountOpen(owner, Currency.EUR)).isEqualTo(1L);
	}

	/** The database's own safeguard: a booking that credits a closed account fails even if the service misses it. */
	@Test
	void refusesMoneyInAClosedAccount() {
		Account opened = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(opened);
		accounts.save(opened.close(Instant.parse("2026-12-20T14:30:00Z")));
		entityManager.flush();

		assertThatThrownBy(() -> entityManager.getEntityManager()
			.createNativeQuery("UPDATE account SET balance_minor = 5000 WHERE id = :id")
			.setParameter("id", opened.id())
			.executeUpdate())
			.rootCause()
			.hasMessageContaining("violates check constraint \"account_closed_holds_no_money\"");
	}

	/** The database's own safeguard (Q5): a closed account has a closing time, and an open account has none. */
	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', textBlock = """
			# row                          | change to a stored open account
			closed without a closing time  | status = 'CLOSED'
			open with a closing time       | closed_at = TIMESTAMPTZ '2026-12-20 14:30:00+00'
			""")
	void refusesAClosingTimeThatDoesNotMatchTheStatus(String row, String change) {
		Account opened = Account.open(UUID.randomUUID(), UUID.randomUUID(), Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(opened);
		entityManager.flush();

		assertThatThrownBy(() -> entityManager.getEntityManager()
			.createNativeQuery("UPDATE account SET " + change + " WHERE id = :id")
			.setParameter("id", opened.id())
			.executeUpdate())
			.rootCause()
			.hasMessageContaining("violates check constraint \"account_closed_at_only_when_closed\"");
	}

	/** The database's own safeguard: an account is open or closed, and nothing else. */
	@Test
	void refusesAnUnknownStatus() {
		Account opened = Account.open(UUID.randomUUID(), UUID.randomUUID(), Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(opened);
		entityManager.flush();

		assertThatThrownBy(() -> entityManager.getEntityManager()
			.createNativeQuery("UPDATE account SET status = 'FROZEN' WHERE id = :id")
			.setParameter("id", opened.id())
			.executeUpdate())
			.rootCause()
			.hasMessageContaining("violates check constraint \"account_status_known\"");
	}

	/**
	 * A read before the locks must not hide what another transaction committed meanwhile: closing reads the account
	 * first, to learn its currency, and must see after the locks that a request with another key closed it.
	 */
	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void showsAnAccountClosedByAnotherTransactionAfterAnEarlierRead() {
		// Committed and stays, so it belongs to a customer no other test uses.
		UUID owner = UUID.randomUUID();
		Account a1 = Account.open(UUID.randomUUID(), owner, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		transactions.executeWithoutResult(status -> accounts.save(a1));
		TransactionTemplate anotherRequest = new TransactionTemplate(transactionManager);
		anotherRequest.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

		transactions.executeWithoutResult(status -> {
			assertThat(accounts.findById(a1.id())).hasValueSatisfying(
					account -> assertThat(account.status()).isEqualTo(new AccountStatus.Open()));
			anotherRequest.executeWithoutResult(
					meanwhile -> accounts.save(a1.close(Instant.parse("2026-12-20T14:30:00Z"))));

			assertThat(accounts.lockOpenInCurrency(owner, Currency.EUR)).isEmpty();
			assertThat(accounts.findById(a1.id())).hasValueSatisfying(account -> assertThat(account.status())
				.isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z"))));
		});
	}

	/**
	 * Closing holds every open account of the customer in the currency until it commits, so no booking can credit one
	 * between the balance check and the write, and no other close or open can change the default meanwhile. A booking's
	 * lock is stood in for by {@code FOR UPDATE NOWAIT}, which fails at once instead of waiting.
	 */
	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void locksTheOpenAccountsInACurrencyInIdOrderUntilTheTransactionEnds() throws Exception {
		// These accounts are committed and stay, so they belong to a customer no other test uses: another default EUR
		// account for the same customer would break the one-default index in whichever test came next.
		UUID owner = UUID.randomUUID();
		UUID larger = UUID.fromString("80000000-0000-4000-8000-0000000000a1");
		UUID smaller = UUID.fromString("7fffffff-0000-4000-8000-0000000000a2");
		transactions.executeWithoutResult(status -> {
			accounts.save(Account.open(larger, owner, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z")));
			accounts.save(Account.open(smaller, owner, Currency.EUR, 1, Instant.parse("2026-12-20T09:01:00Z")));
		});

		transactions.executeWithoutResult(status -> {
			// PostgreSQL's order, the ids' text: 7fffffff… before 80000000….
			assertThat(accounts.lockOpenInCurrency(owner, Currency.EUR)).extracting(Account::id)
				.containsExactly(smaller, larger);

			try (ExecutorService booking = Executors.newSingleThreadExecutor()) {
				for (UUID id : new UUID[] { smaller, larger }) {
					Future<?> lockedMeanwhile = booking.submit(() -> jdbc
						.sql("SELECT id FROM account WHERE id = :id FOR UPDATE NOWAIT")
						.param("id", id)
						.query()
						.singleValue());

					assertThatThrownBy(() -> lockedMeanwhile.get(10, TimeUnit.SECONDS))
						.rootCause()
						.hasMessageContaining("could not obtain lock on row in relation \"account\"");
				}
			}
		});
	}

	@Test
	void refusesASecondDefaultAccountForTheSameCustomerAndCurrency() {
		accounts.save(Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z")));
		entityManager.flush();

		Account secondDefault = new Account(UUID.randomUUID(), ANNA, new Money(0L, Currency.EUR), true,
				Instant.parse("2026-12-20T09:00:00Z"));

		// save writes at once, so the database refuses it there.
		assertThatThrownBy(() -> accounts.save(secondDefault)).rootCause()
			.hasMessageContaining("duplicate key value violates unique constraint \"account_one_default_per_currency\"");
	}

}
