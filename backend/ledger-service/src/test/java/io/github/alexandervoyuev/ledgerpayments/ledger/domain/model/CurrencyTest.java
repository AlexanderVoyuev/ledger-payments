package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;

class CurrencyTest {

	@Test
	void supportsOnlyEuroAndUsDollar() {
		assertThat(Currency.of("EUR")).isEqualTo(Currency.EUR);
		assertThat(Currency.of("USD")).isEqualTo(Currency.USD);
		assertThatExceptionOfType(UnsupportedCurrencyException.class).isThrownBy(() -> Currency.of("GBP"))
			.withMessage("Currency GBP is not supported");
	}

}
