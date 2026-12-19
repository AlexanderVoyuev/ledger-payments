package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;

public interface OpenAccountUseCase {

	/**
	 * Opens an account that belongs to {@code ownerId}, the customer who asked for it, at most once per request key
	 * and customer.
	 */
	OpenAccountResult open(UUID ownerId, String idempotencyKey, Currency currency);

}
