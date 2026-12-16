package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AccountTest {

	@Test
	void startsOpen() {
		Account account = Account.open(Currency.EUR);

		assertThat(account.status()).isEqualTo(new AccountStatus.Open());
	}

}
