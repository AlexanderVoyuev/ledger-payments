package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.UUID;

public interface CloseAccountUseCase {

	/**
	 * The account, closed. An account that is not empty stays open. An account of another customer is not found, as if
	 * it did not exist. A retry with the same request key gets the first answer again.
	 */
	CloseAccountResult close(UUID id, UUID customerId, String idempotencyKey);

}
