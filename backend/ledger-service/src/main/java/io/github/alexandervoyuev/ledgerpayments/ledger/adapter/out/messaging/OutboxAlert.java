package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Tells the operator that events are not being published (publish-journal-entries.md Rule 5, Q6 and Q13). */
@Component
class OutboxAlert {

	private static final Logger log = LoggerFactory.getLogger(OutboxAlert.class);

	private static final Duration LIMIT = Duration.ofMinutes(5);

	private final JdbcClient jdbc;

	private final Clock clock;

	/** Two checks can overlap when the database is slow; only the one that changes this writes a line. */
	private final AtomicBoolean alerted = new AtomicBoolean();

	OutboxAlert(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * At a fixed rate, never with a fixed delay: Spring runs all fixed-delay tasks on one thread, and the relay holds it
	 * for minutes while Kafka does not answer, which is when this alert is needed.
	 */
	@Scheduled(fixedRate = 5000)
	void checkOldestWaitingEvent() {
		Waiting waiting = waitingEvents();
		Duration age = waiting.events() == 0 ? Duration.ZERO
				: Duration.between(waiting.oldestBookedAt().toInstant(), clock.instant());
		boolean late = age.compareTo(LIMIT) >= 0;
		if (late && alerted.compareAndSet(false, true)) {
			log.error("The oldest unpublished event of ledger.entries is {} minutes old, and {} events are waiting",
					age.toMinutes(), waiting.events());
		}
		// Not "nothing waits": with steady bookings some event always does, and a second outage would raise no alert.
		if (!late && alerted.compareAndSet(true, false)) {
			log.info("The late events of ledger.entries are published: no event has waited {} minutes any more",
					LIMIT.toMinutes());
		}
	}

	private Waiting waitingEvents() {
		return jdbc.sql("""
				SELECT count(*) AS events, min((payload ->> 'bookedAt')::timestamptz) AS oldest_booked_at FROM outbox_event
				WHERE published_at IS NULL""")
			.query(Waiting.class)
			.single();
	}

	/** {@code oldestBookedAt} is null when no event waits. */
	private record Waiting(long events, OffsetDateTime oldestBookedAt) {
	}

}
