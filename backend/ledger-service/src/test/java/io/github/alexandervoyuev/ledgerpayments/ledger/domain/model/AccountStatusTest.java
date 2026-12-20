package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;

class AccountStatusTest {

	@Test
	void cannotBeClosedWithoutAClosingTime() {
		assertThatNullPointerException()
			.isThrownBy(() -> new AccountStatus.Closed(null))
			.withMessage("A closed account must have a closing time");
	}

}
