package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** The request key was already used for another request. */
public class IdempotencyKeyReusedException extends RuntimeException {

	public IdempotencyKeyReusedException() {
		super("This Idempotency-Key was already used for another request");
	}

}
