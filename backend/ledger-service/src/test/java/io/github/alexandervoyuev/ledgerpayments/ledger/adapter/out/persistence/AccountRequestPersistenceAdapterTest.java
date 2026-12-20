package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({ TestcontainersConfiguration.class, AccountPersistenceAdapter.class, AccountRequestPersistenceAdapter.class })
class AccountRequestPersistenceAdapterTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b8e14c62-7a3d-4f09-8c5b-1e2d9f7a6c30");

	private static final Instant NOW = Instant.parse("2026-12-19T09:00:00Z");

	/** 24 hours before {@link #NOW}: a request received after this is remembered at {@code NOW}. */
	private static final Instant REMEMBERED_AFTER = Instant.parse("2026-12-18T09:00:00Z");

	private final AccountPersistenceAdapter accounts;

	private final AccountRequestPersistenceAdapter requests;

	private final TestEntityManager entityManager;

	AccountRequestPersistenceAdapterTest(@Autowired AccountPersistenceAdapter accounts,
			@Autowired AccountRequestPersistenceAdapter requests, @Autowired TestEntityManager entityManager) {
		this.accounts = accounts;
		this.requests = requests;
		this.entityManager = entityManager;
	}

	@Test
	void remembersWhichAccountACustomersKeyOpened() {
		Account opened = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(opened);

		requests.save(new AccountRequest(ANNA, "K1", Currency.EUR, opened.id(), NOW));
		entityManager.flush();
		entityManager.clear();

		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER))
			.contains(new AccountRequest(ANNA, "K1", Currency.EUR, opened.id(), NOW));
		assertThat(requests.find(JOHN, "K1", REMEMBERED_AFTER)).isEmpty();
	}

	@Test
	void remembersThatACustomersKeyClosedAnAccount() {
		Account closed = Account.open(UUID.randomUUID(), ANNA, Currency.USD, 0, Instant.parse("2026-12-18T10:00:00Z"))
			.close(NOW);
		accounts.save(closed);

		requests.save(new AccountRequest(ANNA, "K1", AccountRequest.Kind.CLOSE, Currency.USD, closed.id(), NOW));
		entityManager.flush();
		entityManager.clear();

		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER))
			.contains(new AccountRequest(ANNA, "K1", AccountRequest.Kind.CLOSE, Currency.USD, closed.id(), NOW));
	}

	@Test
	void keepsTheFirstRequestSavedUnderACustomersKey() {
		Account first = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		Account second = Account.open(UUID.randomUUID(), ANNA, Currency.USD, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(first);
		accounts.save(second);
		assertThat(requests.save(new AccountRequest(ANNA, "K1", Currency.EUR, first.id(), NOW))).isTrue();

		boolean saved = requests.save(new AccountRequest(ANNA, "K1", Currency.USD, second.id(), NOW));
		entityManager.flush();
		entityManager.clear();

		assertThat(saved).isFalse();
		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER))
			.contains(new AccountRequest(ANNA, "K1", Currency.EUR, first.id(), NOW));
	}

	@Test
	void forgetsARequestReceivedMoreThan24HoursAgoSoItsKeyOpensANewAccount() {
		Account first = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		Account second = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 1, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(first);
		accounts.save(second);
		// 24 hours and 1 second before NOW
		requests.save(new AccountRequest(ANNA, "K1", Currency.EUR, first.id(), Instant.parse("2026-12-18T08:59:59Z")));
		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER)).isEmpty();

		boolean saved = requests.save(new AccountRequest(ANNA, "K1", Currency.EUR, second.id(), NOW));
		entityManager.flush();
		entityManager.clear();

		assertThat(saved).isTrue();
		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER))
			.contains(new AccountRequest(ANNA, "K1", Currency.EUR, second.id(), NOW));
	}

	@Test
	void forgetsARequestExactly24HoursAfterItWasReceived() {
		Account first = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		Account second = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 1, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(first);
		accounts.save(second);
		// exactly 24 hours before NOW
		requests.save(new AccountRequest(ANNA, "K1", Currency.EUR, first.id(), Instant.parse("2026-12-18T09:00:00Z")));
		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER)).isEmpty();

		boolean saved = requests.save(new AccountRequest(ANNA, "K1", Currency.EUR, second.id(), NOW));
		entityManager.flush();
		entityManager.clear();

		assertThat(saved).isTrue();
		assertThat(requests.find(ANNA, "K1", REMEMBERED_AFTER))
			.contains(new AccountRequest(ANNA, "K1", Currency.EUR, second.id(), NOW));
	}

}
