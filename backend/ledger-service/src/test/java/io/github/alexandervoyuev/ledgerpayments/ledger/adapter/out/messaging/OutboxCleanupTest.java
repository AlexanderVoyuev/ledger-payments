package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@DataJpaTest
@Import(TestcontainersConfiguration.class)
class OutboxCleanupTest {

	private static final Instant NOW = Instant.parse("2026-12-25T10:15:30Z");

	private static final Instant SEVEN_DAYS_AGO = Instant.parse("2026-12-18T10:15:30Z");

	private final JdbcClient jdbc;

	private final OutboxCleanup cleanup;

	OutboxCleanupTest(@Autowired JdbcClient jdbc) {
		this.jdbc = jdbc;
		this.cleanup = new OutboxCleanup(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	/**
	 * Only an event published more than 7 days ago is removed (publish-journal-entries.md Rule 6). An unpublished one is a
	 * money movement that nobody was told about, so the database itself refuses to delete it.
	 */
	@Test
	void removesOnlyEventsPublishedMoreThanSevenDaysAgo() {
		storeEvent(SEVEN_DAYS_AGO.minusMillis(1));
		UUID publishedSevenDaysAgo = storeEvent(SEVEN_DAYS_AGO);
		UUID unpublished = storeEvent(null);

		cleanup.removeOldPublishedEvents();

		assertThat(storedEvents()).containsExactly(publishedSevenDaysAgo, unpublished);
		assertThatThrownBy(() -> jdbc.sql("DELETE FROM outbox_event WHERE event_key = :key").param("key", unpublished).update())
			.hasMessageContaining("is not published yet");
	}

	private UUID storeEvent(Instant publishedAt) {
		UUID account = UUID.randomUUID();
		jdbc.sql("INSERT INTO outbox_event (event_key, payload, published_at) VALUES (:key, '{}', :publishedAt::timestamptz)")
			.param("key", account)
			.param("publishedAt", publishedAt == null ? null : publishedAt.toString())
			.update();
		return account;
	}

	private List<UUID> storedEvents() {
		return jdbc.sql("SELECT event_key FROM outbox_event ORDER BY seq").query(UUID.class).list();
	}

}
