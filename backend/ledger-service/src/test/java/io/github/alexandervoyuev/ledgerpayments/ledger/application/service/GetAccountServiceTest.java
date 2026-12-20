package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.junit.jupiter.api.Test;

class GetAccountServiceTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b8e14c62-7a3d-4f09-8c5b-1e2d9f7a6c30");

	private final InMemoryAccounts accounts = new InMemoryAccounts();

	private final GetAccountService service = new GetAccountService(accounts);

	@Test
	void showsAnAccountOnlyToItsOwner() {
		Account annas = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		accounts.save(annas);

		assertThat(service.get(annas.id(), ANNA)).contains(annas);
		assertThat(service.get(annas.id(), JOHN)).isEmpty();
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

}
