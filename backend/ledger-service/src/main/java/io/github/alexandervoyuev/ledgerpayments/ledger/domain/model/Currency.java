package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.Arrays;

/** The currencies an account can be opened in. */
public enum Currency {

	EUR, USD;

	public static Currency of(String code) {
		return Arrays.stream(values())
			.filter(currency -> currency.name().equals(code))
			.findFirst()
			.orElseThrow(() -> new UnsupportedCurrencyException(code));
	}

}
