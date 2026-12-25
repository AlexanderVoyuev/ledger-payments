package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes the events that committed bookings left in the outbox (publish-journal-entries.md Rule 1). Every copy of the
 * service runs a relay, but only one publishes at a time (Rule 3, ADR 11).
 */
@Component
class OutboxRelay {

	private static final String TOPIC = "ledger.entries";

	private static final String LOCK_KEY = "outbox-relay:" + TOPIC;

	private static final Duration FIRST_PAUSE = Duration.ofMillis(200);

	private static final Duration LONGEST_PAUSE = Duration.ofSeconds(10);

	private final JdbcTemplate jdbc;

	private final KafkaTemplate<String, String> kafka;

	private final Clock clock;

	private Duration nextPause = FIRST_PAUSE;

	private Instant pausedUntil = Instant.MIN;

	OutboxRelay(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka, Clock clock) {
		this.jdbc = jdbc;
		this.kafka = kafka;
		this.clock = clock;
	}

	/**
	 * Does nothing during the pause after a failed attempt (Rule 5, Q14), or while another copy publishes. The lock belongs
	 * to the database session, so PostgreSQL frees it when this copy stops. The events are read and marked in that same
	 * session: a copy that lost the lock cannot mark an event, and its run ends there.
	 */
	@Scheduled(fixedDelay = 200)
	void publishStoredEvents() {
		if (clock.instant().isBefore(pausedUntil)) {
			return;
		}
		jdbc.execute((ConnectionCallback<Void>) connection -> {
			JdbcClient session = JdbcClient.create(new SingleConnectionDataSource(connection, true));
			if (tryLock(session)) {
				try {
					publishWaitingEvents(session);
				}
				finally {
					// The connection goes back to the pool, and would keep the lock.
					unlock(session);
				}
			}
			return null;
		});
	}

	/**
	 * One event at a time, each marked only once Kafka has taken it: a failure stops the run, so nothing overtakes the
	 * event that failed, and the next run starts with it again. No transaction is held open while Kafka answers.
	 */
	private void publishWaitingEvents(JdbcClient session) {
		for (StoredEvent event : waitingEvents(session)) {
			send(event);
			markPublished(session, event);
		}
	}

	/** Returns once Kafka has taken the event. Each failure in a row makes the pause before the next attempt longer. */
	private void send(StoredEvent event) {
		try {
			kafka.send(message(event)).join();
			nextPause = FIRST_PAUSE;
		}
		catch (RuntimeException ex) {
			pausedUntil = clock.instant().plus(nextPause);
			Duration doubled = nextPause.multipliedBy(2);
			nextPause = doubled.compareTo(LONGEST_PAUSE) < 0 ? doubled : LONGEST_PAUSE;
			throw ex;
		}
	}

	private static boolean tryLock(JdbcClient session) {
		return session.sql("SELECT pg_try_advisory_lock(hashtextextended(:lockKey, 0))")
			.param("lockKey", LOCK_KEY)
			.query(Boolean.class)
			.single();
	}

	private static void unlock(JdbcClient session) {
		session.sql("SELECT pg_advisory_unlock(hashtextextended(:lockKey, 0))")
			.param("lockKey", LOCK_KEY)
			.query(Boolean.class)
			.single();
	}

	/** The id is a header, so a consumer can skip a repeat before it reads the event. */
	private static ProducerRecord<String, String> message(StoredEvent event) {
		ProducerRecord<String, String> message = new ProducerRecord<>(TOPIC, event.key(), event.payload());
		message.headers().add("event-id", event.eventId().getBytes(StandardCharsets.UTF_8));
		return message;
	}

	private static List<StoredEvent> waitingEvents(JdbcClient session) {
		return session.sql("""
				SELECT seq, event_id::text AS event_id, event_key::text AS key, payload::text AS payload FROM outbox_event
				WHERE published_at IS NULL ORDER BY seq LIMIT 500""")
			.query(StoredEvent.class)
			.list();
	}

	private void markPublished(JdbcClient session, StoredEvent event) {
		session.sql("UPDATE outbox_event SET published_at = :publishedAt WHERE seq = :seq")
			.param("publishedAt", clock.instant().atOffset(ZoneOffset.UTC))
			.param("seq", event.seq())
			.update();
	}

	private record StoredEvent(long seq, String eventId, String key, String payload) {
	}

}
