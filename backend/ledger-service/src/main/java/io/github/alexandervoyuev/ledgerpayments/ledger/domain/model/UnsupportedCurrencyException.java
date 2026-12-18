package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

public class UnsupportedCurrencyException extends RuntimeException {

	UnsupportedCurrencyException(String code) {
		super("Currency " + code + " is not supported");
	}

}
