package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({ TestcontainersConfiguration.class, AccountPersistenceAdapter.class })
class AccountPersistenceAdapterTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private final AccountPersistenceAdapter accounts;

	private final TestEntityManager entityManager;

	AccountPersistenceAdapterTest(@Autowired AccountPersistenceAdapter accounts,
			@Autowired TestEntityManager entityManager) {
		this.accounts = accounts;
		this.entityManager = entityManager;
	}

	@Test
	void readsBackAnOpenedAccountWithAZeroBalance() {
		Account opened = Account.open(ANNA, Currency.EUR);

		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(opened.id())).hasValueSatisfying(account -> {
			assertThat(account.id()).isEqualTo(opened.id());
			assertThat(account.balance()).isEqualTo(new Money(0L, Currency.EUR));
		});
	}

	@Test
	void neverChangesTheCurrencyOfAStoredAccount() {
		Account opened = Account.open(ANNA, Currency.EUR);
		accounts.save(opened);
		entityManager.flush();
		entityManager.clear();

		accounts.save(new Account(opened.id(), ANNA, new Money(0L, Currency.USD)));
		entityManager.flush();
		entityManager.clear();

		assertThat(accounts.findById(opened.id())).contains(new Account(opened.id(), ANNA, new Money(0L, Currency.EUR)));
	}

}
