package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** The test calls the relay itself: a slice does not start its schedule. It commits, because the relay sees only that. */
@DataJpaTest
@ImportAutoConfiguration({ JacksonAutoConfiguration.class, KafkaAutoConfiguration.class })
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, OutboxWriter.class,
		OutboxRelay.class })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ExtendWith(LedgerInvariants.class)
class OutboxRelayTest {

	private static final String TOPIC = "ledger.entries";

	private final OutboxWriter outbox;

	private final OutboxRelay relay;

	private final KafkaContainer kafka;

	private final PlatformTransactionManager transactionManager;

	private final JdbcClient jdbc;

	private final DataSource dataSource;

	private final AutowireCapableBeanFactory beans;

	private final JdbcTemplate jdbcTemplate;

	private final KafkaTemplate<String, String> kafkaTemplate;

	OutboxRelayTest(@Autowired OutboxWriter outbox, @Autowired OutboxRelay relay, @Autowired KafkaContainer kafka,
			@Autowired PlatformTransactionManager transactionManager, @Autowired JdbcClient jdbc,
			@Autowired DataSource dataSource, @Autowired AutowireCapableBeanFactory beans,
			@Autowired JdbcTemplate jdbcTemplate, @Autowired KafkaTemplate<String, String> kafkaTemplate) {
		this.outbox = outbox;
		this.relay = relay;
		this.kafka = kafka;
		this.transactionManager = transactionManager;
		this.jdbc = jdbc;
		this.dataSource = dataSource;
		this.beans = beans;
		this.jdbcTemplate = jdbcTemplate;
		this.kafkaTemplate = kafkaTemplate;
	}

	/**
	 * Every booked entry is published (publish-journal-entries.md Rule 1), also one that commits late. T1 stores its events
	 * first, so they have the smaller numbers, but T2 commits first and is published while T1 is still open. T1's events
	 * must follow once it commits, and T2's are not published again.
	 */
	@Test
	void publishesAnEventWhoseBookingCommitsAfterALaterOneWasPublished() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		UUID maria = UUID.randomUUID();
		UUID peter = UUID.randomUUID();

		inTransaction(Propagation.REQUIRED, () -> {
			publishTransfer(anna, john);
			inTransaction(Propagation.REQUIRES_NEW, () -> publishTransfer(maria, peter));
			// Outside T1's transaction, as the relay runs, so it cannot see T1's events yet.
			inTransaction(Propagation.NOT_SUPPORTED, relay::publishStoredEvents);
			assertThat(publishedKeys(anna, john, maria, peter)).containsExactlyInAnyOrder(maria.toString(), peter.toString());
		});
		relay.publishStoredEvents();

		assertThat(publishedKeys(anna, john, maria, peter)).containsExactlyInAnyOrder(maria.toString(), peter.toString(), anna.toString(),
				john.toString());
	}

	/**
	 * An event can reach Kafka twice, always with the same id, so a consumer can skip the repeat and never counts money
	 * twice (publish-journal-entries.md Rule 4). The mark is taken back here, as if the ledger had stopped after Kafka
	 * took the events and before it noted that.
	 */
	@Test
	void publishesAnEventAgainWithTheSameId() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		publishTransfer(anna, john);
		relay.publishStoredEvents();
		jdbc.sql("UPDATE outbox_event SET published_at = NULL WHERE event_key IN (:keys)")
			.param("keys", List.of(anna, john))
			.update();

		relay.publishStoredEvents();

		List<String> annasIds = eventIds(anna);
		List<String> johnsIds = eventIds(john);
		assertThat(annasIds).hasSize(2);
		assertThat(annasIds.get(1)).isEqualTo(annasIds.get(0));
		assertThat(johnsIds).hasSize(2);
		assertThat(johnsIds.get(1)).isEqualTo(johnsIds.get(0));
		// Two events, not one: each has its own id.
		assertThat(annasIds.get(0)).isNotEqualTo(johnsIds.get(0));
	}

	/**
	 * Only one copy of the service publishes at a time, and another takes over if it stops (publish-journal-entries.md
	 * Rule 3, Q5). The test locks the row of Anna's event, so the first copy has sent it and waits to mark it. The second
	 * copy publishes nothing meanwhile. Then the first copy loses its database session, as when it stops, and the second
	 * publishes what is not marked: Anna's event again, with the same id, and John's.
	 */
	@Test
	void leavesPublishingToOneCopyUntilThatOneStops() throws Exception {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		publishTransfer(anna, john);
		OutboxRelay secondCopy = beans.createBean(OutboxRelay.class);

		try (ExecutorService copies = Executors.newFixedThreadPool(2); Connection rowLock = dataSource.getConnection()) {
			rowLock.setAutoCommit(false);
			try {
				int lockHolder = lockEventOf(rowLock, anna);
				Future<?> firstRun = copies.submit(relay::publishStoredEvents);
				int firstCopysSession = awaitSessionWaitingFor(lockHolder);

				assertThat(copies.submit(secondCopy::publishStoredEvents)).succeedsWithin(Duration.ofSeconds(5));
				assertThat(publishedKeys(anna, john)).containsExactly(anna.toString());

				jdbc.sql("SELECT pg_terminate_backend(:pid)").param("pid", firstCopysSession).query(Boolean.class).single();
				assertThat(firstRun).failsWithin(Duration.ofSeconds(5));
			}
			finally {
				rowLock.rollback();
			}
		}
		secondCopy.publishStoredEvents();

		assertThat(publishedKeys(anna, john)).containsExactlyInAnyOrder(anna.toString(), anna.toString(), john.toString());
		assertThat(eventIds(anna)).hasSize(2).containsOnly(eventIds(anna).getFirst());
	}

	/**
	 * An event that Kafka refuses is tried again after pauses that grow from 200 ms to 10 seconds, and start from 200 ms
	 * again once an event was published (publish-journal-entries.md Rule 5, Q6 and Q14). While Kafka refuses, a run that
	 * tries the event fails, and a run inside the pause does nothing. Only the test moves this relay's clock.
	 */
	@Test
	void triesARefusedEventAgainAfterGrowingPauses() throws Exception {
		SteppedClock clock = new SteppedClock();
		OutboxRelay pausingRelay = new OutboxRelay(jdbcTemplate, kafkaTemplate, clock);
		UUID anna = UUID.randomUUID();
		// The topic exists once something is published.
		publishTransfer(UUID.randomUUID(), UUID.randomUUID());
		pausingRelay.publishStoredEvents();

		try {
			setLargestMessage("100");
			publishTransfer(anna, UUID.randomUUID());
			assertThatThrownBy(pausingRelay::publishStoredEvents).hasRootCauseInstanceOf(RecordTooLargeException.class);
			for (long pause : new long[] { 200, 400, 800, 1600, 3200, 6400, 10_000, 10_000 }) {
				assertTriesAgainAfterExactly(pause, pausingRelay, clock);
			}

			setLargestMessage("1048588");
			clock.moveForward(10_000);
			pausingRelay.publishStoredEvents();
			assertThat(publishedKeys(anna)).containsExactly(anna.toString());

			setLargestMessage("100");
			publishTransfer(anna, UUID.randomUUID());
			assertThatThrownBy(pausingRelay::publishStoredEvents).hasRootCauseInstanceOf(RecordTooLargeException.class);
			assertTriesAgainAfterExactly(200, pausingRelay, clock);
		}
		finally {
			// Tests share the topic and the outbox: leave no limit and no waiting event behind.
			setLargestMessage("1048588");
			relay.publishStoredEvents();
		}
	}

	private static void assertTriesAgainAfterExactly(long pauseMillis, OutboxRelay relay, SteppedClock clock) {
		clock.moveForward(pauseMillis - 1);
		assertThatCode(relay::publishStoredEvents).as("1 ms before the pause of %d ms ends", pauseMillis)
			.doesNotThrowAnyException();
		clock.moveForward(1);
		assertThatThrownBy(relay::publishStoredEvents).as("after the pause of %d ms", pauseMillis)
			.hasRootCauseInstanceOf(RecordTooLargeException.class);
	}

	/** The largest message, in bytes, that Kafka takes on the topic. Returns once the broker reports the new limit. */
	private void setLargestMessage(String bytes) throws Exception {
		ConfigResource topic = new ConfigResource(ConfigResource.Type.TOPIC, TOPIC);
		try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
			admin.incrementalAlterConfigs(Map.of(topic,
					List.of(new AlterConfigOp(new ConfigEntry("max.message.bytes", bytes), AlterConfigOp.OpType.SET))))
				.all()
				.get(10, TimeUnit.SECONDS);
			await().atMost(Duration.ofSeconds(10))
				.until(() -> admin.describeConfigs(List.of(topic)).all().get().get(topic).get("max.message.bytes").value(),
						bytes::equals);
		}
	}

	/** Stands still until the test moves it. */
	private static final class SteppedClock extends Clock {

		private Instant now = Instant.parse("2026-12-25T10:15:30Z");

		private void moveForward(long millis) {
			now = now.plusMillis(millis);
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			throw new UnsupportedOperationException("The service works in UTC");
		}

	}

	/** Locks the account's event until the transaction ends, and returns the id of the session that holds it. */
	private static int lockEventOf(Connection connection, UUID account) throws SQLException {
		try (PreparedStatement select = connection
			.prepareStatement("SELECT pg_backend_pid() FROM outbox_event WHERE event_key = ? FOR UPDATE")) {
			select.setObject(1, account);
			try (ResultSet row = select.executeQuery()) {
				assertThat(row.next()).isTrue();
				return row.getInt(1);
			}
		}
	}

	/** Waits until one session waits for a lock that {@code lockHolder} holds, and returns its id. */
	private int awaitSessionWaitingFor(int lockHolder) {
		return await().atMost(Duration.ofSeconds(10))
			.until(() -> jdbc.sql("SELECT pid FROM pg_stat_activity WHERE :lockHolder = ANY(pg_blocking_pids(pid))")
				.param("lockHolder", lockHolder)
				.query(Integer.class)
				.list(), pids -> pids.size() == 1)
			.getFirst();
	}

	private void inTransaction(Propagation propagation, Runnable work) {
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		transaction.setPropagationBehavior(propagation.value());
		transaction.executeWithoutResult(status -> work.run());
	}

	/** 10.00 EUR from one account to another that held nothing. */
	private void publishTransfer(UUID from, UUID to) {
		outbox.publish(
				new BookedEntry(UUID.randomUUID(), Instant.parse("2026-12-25T10:15:30Z"),
						List.of(new BookedPosting(new Posting(from, new Money(-1000, Currency.EUR)), new Money(0, Currency.EUR)),
								new BookedPosting(new Posting(to, new Money(1000, Currency.EUR)), new Money(1000, Currency.EUR)))),
				new BookingSource("transfers-service", UUID.randomUUID().toString(), BookingKind.TRANSFER),
				Map.of(from, new LockedAccount(new Money(1000, Currency.EUR), AccountKind.CUSTOMER), to,
						new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER)));
	}

	/** The key of every event published for these accounts, repeats included. */
	private List<String> publishedKeys(UUID... accounts) {
		return published(accounts).stream().map(ConsumerRecord::key).toList();
	}

	/** The id of every event published for this account, repeats included. */
	private List<String> eventIds(UUID account) {
		return published(account).stream()
			.map(message -> message.headers().lastHeader("event-id"))
			.map(header -> header == null ? "no event-id" : new String(header.value(), StandardCharsets.UTF_8))
			.toList();
	}

	/** Every event on the topic for these accounts, up to its end now. Tests share the topic. */
	private List<ConsumerRecord<String, String>> published(UUID... accounts) {
		List<String> keys = Arrays.stream(accounts).map(UUID::toString).toList();
		List<ConsumerRecord<String, String>> messages = new ArrayList<>();
		try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(
				Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()), new StringDeserializer(),
				new StringDeserializer())) {
			List<PartitionInfo> topic = consumer.listTopics().getOrDefault(TOPIC, List.of());
			List<TopicPartition> partitions = topic.stream().map(info -> new TopicPartition(TOPIC, info.partition())).toList();
			consumer.assign(partitions);
			consumer.seekToBeginning(partitions);
			Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
			while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
				for (ConsumerRecord<String, String> message : consumer.poll(Duration.ofMillis(100))) {
					if (keys.contains(message.key())) {
						messages.add(message);
					}
				}
			}
		}
		return messages;
	}

}
