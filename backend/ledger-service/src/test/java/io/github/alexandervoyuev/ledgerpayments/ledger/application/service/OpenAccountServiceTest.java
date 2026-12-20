package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Opened;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Replayed;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRequestRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountLimitReachedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.IdempotencyKeyReusedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;

class OpenAccountServiceTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final Instant NOW = Instant.parse("2026-12-19T09:00:00Z");

	private final InMemoryAccounts accounts = new InMemoryAccounts();

	private final InMemoryAccountRequests requests = new InMemoryAccountRequests();

	private final OpenAccountService service = new OpenAccountService(accounts, requests,
			Clock.fixed(NOW, ZoneOffset.UTC));

	@Test
	void answersARetryWithTheAccountItFirstOpenedAndOpensNoOther() {
		OpenAccountResult first = service.open(ANNA, "K1", Currency.EUR);
		assertThat(first).isInstanceOf(Opened.class);
		UUID a1 = first.account().id();

		OpenAccountResult retry = service.open(ANNA, "K1", Currency.EUR);

		assertThat(retry).isEqualTo(new Replayed(new Account(a1, ANNA, new Money(0L, Currency.EUR), true, NOW)));
		assertThat(accounts.ids()).containsExactly(a1);
	}

	@Test
	void refusesTheKeyOfAnOpenedAccountForAnotherCurrencyAndOpensNothing() {
		UUID a1 = service.open(ANNA, "K1", Currency.EUR).account().id();

		assertThatThrownBy(() -> service.open(ANNA, "K1", Currency.USD))
			.isInstanceOf(IdempotencyKeyReusedException.class);
		assertThat(accounts.ids()).containsExactly(a1);
	}

	@Test
	void answersARetryThatArrivesWhileTheFirstRequestIsOpeningWithTheFirstAccount() {
		UUID a1 = UUID.fromString("c3e9a7b1-5d2f-4a86-b0c4-9e1f7d3a5b28");
		// The first request saves its key and its account in one transaction.
		accounts.save(Account.open(a1, ANNA, Currency.EUR, 0, NOW));
		requests.savedMeanwhile(new AccountRequest(ANNA, "K1", Currency.EUR, a1, NOW));

		OpenAccountResult retry = service.open(ANNA, "K1", Currency.EUR);

		assertThat(retry).isEqualTo(new Replayed(new Account(a1, ANNA, new Money(0L, Currency.EUR), true, NOW)));
		assertThat(accounts.ids()).containsExactly(a1);
	}

	@Test
	void refusesASixthAccountInACurrencyAndOpensNothing() {
		List<UUID> opened = new ArrayList<>();
		for (int i = 1; i <= 5; i++) {
			opened.add(service.open(ANNA, "K" + i, Currency.EUR).account().id());
		}

		assertThatThrownBy(() -> service.open(ANNA, "K6", Currency.EUR))
			.isInstanceOf(AccountLimitReachedException.class);
		assertThat(accounts.ids()).containsExactlyInAnyOrderElementsOf(opened);
	}

	/** Stands in for the database, so the test checks the service and not a mock's script. */
	private static final class InMemoryAccounts implements AccountRepository {

		private final Map<UUID, Account> accounts = new HashMap<>();

		@Override
		public void save(Account account) {
			accounts.put(account.id(), account);
		}

		@Override
		public Optional<Account> findById(UUID id) {
			return Optional.ofNullable(accounts.get(id));
		}

		@Override
		public long lockAndCountOpen(UUID ownerId, Currency currency) {
			return accounts.values().stream()
				.filter(account -> account.isOwnedBy(ownerId) && account.balance().currency() == currency)
				.count();
		}

		/** One thread, so there is nothing to wait for. In the order of the ids' text, as PostgreSQL sorts them. */
		@Override
		public List<Account> lockOpenInCurrency(UUID ownerId, Currency currency) {
			return accounts.values().stream()
				.filter(account -> account.isOwnedBy(ownerId) && account.balance().currency() == currency
						&& account.status() instanceof AccountStatus.Open)
				.sorted(Comparator.comparing(account -> account.id().toString()))
				.toList();
		}

		Iterable<UUID> ids() {
			return accounts.keySet();
		}

	}

	/** Keeps the first request saved under a customer's key, as the primary key in the database does. */
	private static final class InMemoryAccountRequests implements AccountRequestRepository {

		private final Map<String, AccountRequest> requests = new HashMap<>();

		private AccountRequest savedMeanwhile;

		/** Another request with the same key saves it after this one looked for the key, and before this one saves it. */
		void savedMeanwhile(AccountRequest other) {
			savedMeanwhile = other;
		}

		@Override
		public boolean save(AccountRequest request) {
			if (savedMeanwhile != null) {
				requests.put(key(savedMeanwhile.customerId(), savedMeanwhile.idempotencyKey()), savedMeanwhile);
				savedMeanwhile = null;
			}
			return requests.putIfAbsent(key(request.customerId(), request.idempotencyKey()), request) == null;
		}

		@Override
		public Optional<AccountRequest> find(UUID customerId, String idempotencyKey, Instant rememberedAfter) {
			return Optional.ofNullable(requests.get(key(customerId, idempotencyKey)))
				.filter(request -> request.receivedAt().isAfter(rememberedAfter));
		}

		private static String key(UUID customerId, String idempotencyKey) {
			return customerId + "/" + idempotencyKey;
		}

	}

}
