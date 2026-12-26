package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Keeps the outbox small: it is a queue, and the journal is the record (publish-journal-entries.md Rule 6). */
@Component
class OutboxCleanup {

	private static final Duration KEPT_AFTER_PUBLISHING = Duration.ofDays(7);

	private final JdbcClient jdbc;

	private final Clock clock;

	OutboxCleanup(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * An unpublished event has no {@code published_at}, so it never matches, however old it is. At a fixed rate, for the
	 * same reason as {@link OutboxAlert}: the relay can hold the thread of all fixed-delay tasks for minutes.
	 */
	@Scheduled(fixedRate = 10_000)
	void removeOldPublishedEvents() {
		jdbc.sql("DELETE FROM outbox_event WHERE published_at < :keptSince")
			.param("keptSince", clock.instant().minus(KEPT_AFTER_PUBLISHING).atOffset(ZoneOffset.UTC))
			.update();
	}

}
