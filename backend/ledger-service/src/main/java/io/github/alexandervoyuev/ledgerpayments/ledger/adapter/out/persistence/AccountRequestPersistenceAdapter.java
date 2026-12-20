package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRequestRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL, not JPA: saving must happen at once and say whether the key was free, and PostgreSQL makes it wait for
 * another transaction that is saving the same key. A forgotten request is replaced in the same statement, so two
 * requests that reuse a forgotten key at the same moment still act once.
 */
@Repository
class AccountRequestPersistenceAdapter implements AccountRequestRepository {

	private final JdbcClient jdbc;

	AccountRequestPersistenceAdapter(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public boolean save(AccountRequest request) {
		return jdbc.sql("""
				INSERT INTO account_request (customer_id, idempotency_key, kind, currency, account_id, received_at)
				VALUES (:customerId, :idempotencyKey, :kind, :currency, :accountId, :receivedAt)
				ON CONFLICT (customer_id, idempotency_key) DO UPDATE
				SET kind = EXCLUDED.kind, currency = EXCLUDED.currency, account_id = EXCLUDED.account_id,
					received_at = EXCLUDED.received_at
				WHERE account_request.received_at <= :rememberedAfter
				""")
			.param("customerId", request.customerId())
			.param("idempotencyKey", request.idempotencyKey())
			.param("kind", request.kind().name())
			.param("currency", request.currency().name())
			.param("accountId", request.accountId())
			.param("receivedAt", timestamp(request.receivedAt()))
			.param("rememberedAfter", timestamp(AccountRequest.rememberedAfter(request.receivedAt())))
			.update() == 1;
	}

	@Override
	public Optional<AccountRequest> find(UUID customerId, String idempotencyKey, Instant rememberedAfter) {
		return jdbc.sql("""
				SELECT kind, currency, account_id, received_at
				FROM account_request
				WHERE customer_id = :customerId AND idempotency_key = :idempotencyKey AND received_at > :rememberedAfter
				""")
			.param("customerId", customerId)
			.param("idempotencyKey", idempotencyKey)
			.param("rememberedAfter", timestamp(rememberedAfter))
			.query((row, rowNumber) -> new AccountRequest(customerId, idempotencyKey,
					AccountRequest.Kind.valueOf(row.getString("kind")), Currency.valueOf(row.getString("currency")), row.getObject("account_id", UUID.class),
					row.getObject("received_at", OffsetDateTime.class).toInstant()))
			.optional();
	}

	/** {@code timestamptz} in UTC: the JDBC driver takes an {@link OffsetDateTime}, not an {@link Instant}. */
	private static OffsetDateTime timestamp(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}
