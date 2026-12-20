package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRequestRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.junit.jupiter.api.Test;

class CloseAccountServiceTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b3e81d5a-9f24-4c6b-8a07-2e5d7c1f9b43");

	private final InMemoryAccounts accounts = new InMemoryAccounts();

	private final InMemoryAccountRequests requests = new InMemoryAccountRequests();

	private final CloseAccountService service = new CloseAccountService(accounts, requests,
			Clock.fixed(Instant.parse("2026-12-20T14:30:00Z"), ZoneOffset.UTC));

	@Test
	void closesAnEmptyAccountAndStoresItClosed() {
		Account open = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(open);

		Account closed = service.close(open.id(), ANNA, "K1").account();

		assertThat(closed).isEqualTo(open.close(Instant.parse("2026-12-20T14:30:00Z")));
		assertThat(accounts.findById(open.id())).hasValueSatisfying(
				stored -> assertThat(stored.status()).isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z"))));
	}

	@Test
	void handsTheDefaultToTheOpenAccountOpenedEarliest() {
		Account a1 = Account.open(UUID.fromString("3c1d9e7a-0000-4000-8000-000000000001"), ANNA, Currency.EUR, 0,
				Instant.parse("2026-12-20T09:00:00Z"));
		Account a2 = Account.open(UUID.fromString("9e7a3c1d-0000-4000-8000-000000000002"), ANNA, Currency.EUR, 1,
				Instant.parse("2026-12-20T09:01:00Z"));
		Account a3 = Account.open(UUID.fromString("1d9e7a3c-0000-4000-8000-000000000003"), ANNA, Currency.EUR, 2,
				Instant.parse("2026-12-20T09:02:00Z"));
		accounts.save(a1);
		accounts.save(a2);
		accounts.save(a3);

		service.close(a1.id(), ANNA, "K1");

		assertThat(accounts.findById(a2.id())).hasValueSatisfying(account -> assertThat(account.isDefault()).isTrue());
		assertThat(accounts.findById(a3.id())).hasValueSatisfying(account -> assertThat(account.isDefault()).isFalse());
	}

	/** PostgreSQL keeps microseconds, so the first answer and every later read show the same closing time. */
	@Test
	void recordsTheClosingTimeToTheMicrosecond() {
		CloseAccountService closingOnANanosecondClock = new CloseAccountService(accounts, requests,
				Clock.fixed(Instant.parse("2026-12-20T14:30:00.123456789Z"), ZoneOffset.UTC));
		Account open = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(open);

		Account closed = closingOnANanosecondClock.close(open.id(), ANNA, "K1").account();

		assertThat(closed.status()).isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00.123456Z")));
	}

	@Test
	void refusesToCloseAnotherCustomersAccountAsIfItDidNotExist() {
		Account annas = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(annas);

		assertThatThrownBy(() -> service.close(annas.id(), JOHN, "K1"))
			.isInstanceOf(AccountNotFoundException.class)
			.hasMessage("Account " + annas.id() + " was not found");
		assertThat(accounts.findById(annas.id())).contains(annas);
	}

	@Test
	void answersARetryWithTheFirstCloseAndClosesNothingAgain() {
		Account open = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(open);
		service.close(open.id(), ANNA, "K1");
		CloseAccountService aMinuteLater = new CloseAccountService(accounts, requests,
				Clock.fixed(Instant.parse("2026-12-20T14:31:00Z"), ZoneOffset.UTC));

		CloseAccountResult retry = aMinuteLater.close(open.id(), ANNA, "K1");

		assertThat(retry)
			.isEqualTo(new CloseAccountResult.Replayed(open.close(Instant.parse("2026-12-20T14:30:00Z"))));
		assertThat(accounts.findById(open.id())).contains(open.close(Instant.parse("2026-12-20T14:30:00Z")));
	}

	/**
	 * A retry that arrives at the same moment: the first request with the key closes the account and saves the key
	 * after this one looked for it. This one closes nothing and gets the first answer.
	 */
	@Test
	void answersAsTheRepeatOfTheSameKeySavedMeanwhile() {
		Account open = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		Account closedMeanwhile = open.close(Instant.parse("2026-12-20T14:29:59Z"));
		accounts.save(closedMeanwhile);
		requests.savedMeanwhile(new AccountRequest(ANNA, "K1", AccountRequest.Kind.CLOSE, Currency.EUR, open.id(),
				Instant.parse("2026-12-20T14:29:59Z")));

		CloseAccountResult result = service.close(open.id(), ANNA, "K1");

		assertThat(result).isEqualTo(new CloseAccountResult.Replayed(closedMeanwhile));
		assertThat(accounts.findById(open.id())).contains(closedMeanwhile);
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
