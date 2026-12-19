package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AccountTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	private static final UUID JOHN = UUID.fromString("b8e14c62-7a3d-4f09-8c5b-1e2d9f7a6c30");

	@Test
	void belongsOnlyToTheCustomerWhoOpensIt() {
		Account account = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0);

		assertThat(account.isOwnedBy(ANNA)).isTrue();
		assertThat(account.isOwnedBy(JOHN)).isFalse();
	}

	@Test
	void cannotExistWithoutAnOwner() {
		assertThatNullPointerException()
			.isThrownBy(() -> new Account(UUID.randomUUID(), null, new Money(0L, Currency.EUR), true))
			.withMessage("An account must have an owner");
	}

	@ParameterizedTest(name = "{0} open in the currency before: default {1}")
	@CsvSource({ "0, true", "1, false" })
	void becomesTheDefaultOnlyAsTheFirstAccountInItsCurrency(long openInCurrency, boolean isDefault) {
		Account account = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, openInCurrency);

		assertThat(account.isDefault()).isEqualTo(isDefault);
	}

	@Test
	void startsOpen() {
		Account account = Account.open(UUID.randomUUID(), ANNA, Currency.EUR, 0);

		assertThat(account.status()).isEqualTo(new AccountStatus.Open());
	}

}
