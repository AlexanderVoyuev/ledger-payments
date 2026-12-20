package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;

/**
 * The key store for requests to open or close an account, saved in the same transaction as the account the request
 * opened or closed.
 */
public interface AccountRequestRepository {

	/**
	 * Saves the request unless the customer's key is still remembered when this request is received, waiting for
	 * another request that is saving it at the same moment. A forgotten request under the same key is replaced.
	 *
	 * @return false when the key is still remembered, saved by this request's retry or by the request it repeats
	 */
	boolean save(AccountRequest request);

	/** The request saved under the customer's key, if it was received after {@code rememberedAfter}. */
	Optional<AccountRequest> find(UUID customerId, String idempotencyKey, Instant rememberedAfter);

}
