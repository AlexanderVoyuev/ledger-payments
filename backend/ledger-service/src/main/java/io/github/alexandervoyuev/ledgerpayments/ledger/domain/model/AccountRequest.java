package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A customer's request to open an account, remembered by its request key (the idempotency key), and the account it
 * opened. A key belongs to one customer: two customers may send the same key. A key is remembered for 24 hours after
 * its request was received; after that it can open another account.
 */
public record AccountRequest(UUID customerId, String idempotencyKey, Currency currency, UUID accountId,
		Instant receivedAt) {

	private static final Duration REMEMBERED_FOR = Duration.ofHours(24);

	/** At {@code now}, a request is remembered only if it was received after the returned moment. */
	public static Instant rememberedAfter(Instant now) {
		return now.minus(REMEMBERED_FOR);
	}

	/**
	 * The first answer again, for a repeat of this request: the account as this request opened it, whatever bookings
	 * changed since, and default if the {@code stored} account is. A request for another currency with the same key is
	 * another request, and is refused.
	 */
	public Account answerRepeat(Currency requested, Account stored) {
		if (requested != currency) {
			throw new IdempotencyKeyReusedException();
		}
		return Account.opened(accountId, customerId, currency, stored.isDefault());
	}

}
