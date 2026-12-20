package io.github.alexandervoyuev.ledgerpayments.ledger.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;

class DefaultAccountTest {

	private static final UUID ANNA = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");

	@Test
	void passesToTheOpenAccountOpenedEarliest() {
		Account a2 = new Account(UUID.fromString("f1a2b3c4-0000-4000-8000-000000000002"), ANNA,
				new Money(0L, Currency.EUR), false, Instant.parse("2026-12-20T09:01:00Z"));
		Account a3 = new Account(UUID.fromString("a1a2b3c4-0000-4000-8000-000000000003"), ANNA,
				new Money(0L, Currency.EUR), false, Instant.parse("2026-12-20T09:02:00Z"));

		assertThat(DefaultAccount.successor(List.of(a3, a2))).contains(a2);
	}

	/**
	 * Ids in the order PostgreSQL sorts them, which is the order of their text: 7fffffff… before 80000000…. Java's
	 * {@code UUID.compareTo} compares signed numbers and would put 80000000… first.
	 */
	@Test
	void passesToTheSmallerAccountIdWhenTwoOpenedAtTheSameTime() {
		Instant sameTime = Instant.parse("2026-12-20T09:01:00Z");
		Account larger = new Account(UUID.fromString("80000000-0000-4000-8000-000000000000"), ANNA,
				new Money(0L, Currency.EUR), false, sameTime);
		Account smaller = new Account(UUID.fromString("7fffffff-0000-4000-8000-000000000000"), ANNA,
				new Money(0L, Currency.EUR), false, sameTime);

		assertThat(DefaultAccount.successor(List.of(larger, smaller))).contains(smaller);
	}

}
