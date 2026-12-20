package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AccountTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b8e14c62-7a3d-4f09-8c5b-1e2d9f7a6c30");

	@Test
	void belongsOnlyToTheCustomerWhoOpensIt() {
		Account account = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));

		assertThat(account.isOwnedBy(ANNA)).isTrue();
		assertThat(account.isOwnedBy(JOHN)).isFalse();
	}

	@Test
	void cannotExistWithoutAnOwner() {
		assertThatNullPointerException()
			.isThrownBy(() -> new Account(UUID.randomUUID(), null, new Money(0L, Currency.EUR), true, Instant.parse("2026-12-20T09:00:00Z")))
			.withMessage("An account must have an owner");
	}

	@ParameterizedTest(name = "{0} open in the currency before: default {1}")
	@CsvSource({ "0, true", "1, false" })
	void becomesTheDefaultOnlyAsTheFirstAccountInItsCurrency(long openInCurrency, boolean isDefault) {
		Account account = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, openInCurrency, Instant.parse("2026-12-20T09:00:00Z"));

		assertThat(account.isDefault()).isEqualTo(isDefault);
	}

	@Test
	void startsOpen() {
		Account account = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));

		assertThat(account.status()).isEqualTo(new AccountStatus.Open());
	}

	@Test
	void closesAtAZeroBalance() {
		UUID id = UUID.randomUUID();
		Account open = Account.open(id, ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));

		Account closed = open.close(Instant.parse("2026-12-20T14:30:00Z"));

		assertThat(closed.status()).isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z")));
		assertThat(closed.id()).isEqualTo(id);
		assertThat(closed.balance()).isEqualTo(new Money(0L, Currency.EUR));
	}

	@Test
	void recordsWhenItClosed() {
		Instant closingTime = Instant.parse("2026-12-20T14:30:00Z");
		Account open = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));

		Account closed = open.close(closingTime);

		assertThat(closed.status()).isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z")));
	}

	@Test
	void isNoLongerTheDefaultOnceClosed() {
		Account firstInEur = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"));
		assertThat(firstInEur.isDefault()).isTrue();

		Account closed = firstInEur.close(Instant.parse("2026-12-20T14:30:00Z"));

		assertThat(closed.isDefault()).isFalse();
	}

	@Test
	void refusesToCloseAnAccountThatIsAlreadyClosed() {
		UUID id = UUID.randomUUID();
		Account closed = Account.open(id, ANNA, Currency.EUR, 0, Instant.parse("2026-12-20T09:00:00Z"))
			.close(Instant.parse("2026-12-20T14:30:00Z"));

		assertThatThrownBy(() -> closed.close(Instant.parse("2026-12-20T15:00:00Z")))
			.isInstanceOf(AccountClosedException.class)
			.hasMessage("Account " + id + " is closed");
		assertThat(closed.status()).isEqualTo(new AccountStatus.Closed(Instant.parse("2026-12-20T14:30:00Z")));
	}

	@Test
	void refusesToCloseAtOneMinorUnit() {
		UUID id = UUID.randomUUID();
		Account holdingOneCent = new Account(id, ANNA, new Money(1L, Currency.EUR), true, Instant.parse("2026-12-20T09:00:00Z"));

		assertThatThrownBy(() -> holdingOneCent.close(Instant.parse("2026-12-20T14:30:00Z")))
			.isInstanceOf(AccountNotEmptyException.class)
			.hasMessage("Account " + id + " is not empty");
	}

}
