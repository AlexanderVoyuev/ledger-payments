package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.EntryEventPublisher;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class OutboxWriter implements EntryEventPublisher {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	OutboxWriter(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	/** Runs inside the booking's transaction, while it holds its accounts' locks, so events keep each account's order. */
	@Override
	public void publish(BookedEntry entry, BookingSource source, Map<UUID, LockedAccount> accounts) {
		for (BookedPosting booked : entry.postings()) {
			PostingEvent event = PostingEvent.of(booked, entry, source, accounts.get(booked.posting().accountId()));
			jdbc.sql("INSERT INTO outbox_event (event_key, payload) VALUES (:accountId, :payload::jsonb)")
				.param("accountId", booked.posting().accountId())
				.param("payload", json.writeValueAsString(event))
				.update();
		}
	}

	/**
	 * What an event says about one posting; its account is the event's key. Never who owns the account or which officer
	 * booked it (publish-journal-entries.md Q4): {@code transferId} is left out of the first money, as in the posting history.
	 * Consumers rely on its format, which is the contract {@code posting-booked.v1.schema.json} in {@code events-contract}.
	 * An optional field or a new kind may be added; any other change needs a new version of the event (Rule 7).
	 */
	private record PostingEvent(String type, int version, UUID entryId, int postingsInEntry, Instant bookedAt, String kind,
			@JsonInclude(JsonInclude.Include.NON_NULL) String transferId, String accountKind, long amountMinor, String currency,
			long balanceAfterMinor) {

		private static final String TYPE = "POSTING_BOOKED";

		private static final int VERSION = 1;

		static PostingEvent of(BookedPosting booked, BookedEntry entry, BookingSource source, LockedAccount account) {
			Money amount = booked.posting().amount();
			return new PostingEvent(TYPE, VERSION, entry.id(), entry.postings().size(), entry.bookedAt(), source.kind().name(),
					source.transferId().orElse(null), account.kind().name(), amount.amountMinor(), amount.currency().name(),
					booked.balanceAfter().amountMinor());
		}

	}

}
