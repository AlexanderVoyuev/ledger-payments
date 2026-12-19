package io.github.alexandervoyuev.ledgerpayments.ledger.domain.service;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountLimitReachedException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.junit.jupiter.api.Test;

class AccountLimitTest {

	@Test
	void allowsTheFifthAccountInACurrencyAndRefusesTheSixth() {
		assertThatNoException().isThrownBy(() -> AccountLimit.allowAnother(Currency.EUR, 4));

		assertThatThrownBy(() -> AccountLimit.allowAnother(Currency.EUR, 5))
			.isInstanceOf(AccountLimitReachedException.class)
			.hasMessage("A customer may hold at most 5 open EUR accounts");
	}

}
