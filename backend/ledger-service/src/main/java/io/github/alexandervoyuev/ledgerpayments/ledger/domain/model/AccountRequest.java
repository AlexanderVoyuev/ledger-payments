package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A customer's request to open or close an account, remembered by its request key (the idempotency key), with the
 * account it opened or closed and that account's currency. A key belongs to one customer: two customers may send the
 * same key. A key belongs to one intended action, whatever kind it is, so opening and closing share one store. A key is
 * remembered for 24 hours after its request was received; after that it can be used for another request.
 */
public record AccountRequest(UUID customerId, String idempotencyKey, Kind kind, Currency currency, UUID accountId,
		Instant receivedAt) {

	private static final Duration REMEMBERED_FOR = Duration.ofHours(24);

	/** What the request did to its account. */
	public enum Kind {
		OPEN, CLOSE
	}

	/** A request that opened the account. */
	public AccountRequest(UUID customerId, String idempotencyKey, Currency currency, UUID accountId,
			Instant receivedAt) {
		this(customerId, idempotencyKey, Kind.OPEN, currency, accountId, receivedAt);
	}

	/** At {@code now}, a request is remembered only if it was received after the returned moment. */
	public static Instant rememberedAfter(Instant now) {
		return now.minus(REMEMBERED_FOR);
	}

	/**
	 * The first answer again, for a repeat of this request: the account as this request opened it, whatever bookings
	 * changed since, and default if the {@code stored} account is. A request for another currency, or a key that closed
	 * an account, is another request with the same key, and is refused.
	 */
	public Account answerRepeat(Currency requested, Account stored) {
		if (kind != Kind.OPEN || requested != currency) {
			throw new IdempotencyKeyReusedException();
		}
		return Account.opened(accountId, customerId, currency, stored.isDefault(), stored.openedAt());
	}

	/**
	 * The first answer again, for a repeat of this request to close the {@code requested} account: the account as it
	 * is {@code stored}, closed for good. A key that opened an account, or closed another one, is another request with
	 * the same key, and is refused.
	 */
	public Account answerCloseRepeat(UUID requested, Account stored) {
		if (kind != Kind.CLOSE || !requested.equals(accountId)) {
			throw new IdempotencyKeyReusedException();
		}
		return stored;
	}

}
