package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** No relay runs in this slice, so events wait until the test marks them. */
@DataJpaTest
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({ TestcontainersConfiguration.class, OutboxWriter.class })
class OutboxAlertTest {

	private static final Instant NOW = Instant.parse("2026-12-25T10:15:30Z");

	private final OutboxWriter outbox;

	private final JdbcClient jdbc;

	private final OutboxAlert alert;

	private final Logger logger = (Logger) LoggerFactory.getLogger(OutboxAlert.class);

	private final ListAppender<ILoggingEvent> log = new ListAppender<>();

	OutboxAlertTest(@Autowired OutboxWriter outbox, @Autowired JdbcClient jdbc) {
		this.outbox = outbox;
		this.jdbc = jdbc;
		this.alert = new OutboxAlert(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@BeforeEach
	void readTheLog() {
		log.start();
		logger.addAppender(log);
	}

	@AfterEach
	void stopReadingTheLog() {
		logger.detachAppender(log);
	}

	/**
	 * One ERROR line once the oldest waiting event is 5 minutes old, however often it is checked, and one INFO line once
	 * nothing waits any more (publish-journal-entries.md Rule 5, Q6 and Q13).
	 */
	@Test
	void alertsOnceWhenTheOldestWaitingEventIsFiveMinutesOldAndSaysWhenAllArePublished() {
		storeTransferBookedAt(NOW.minusSeconds(5 * 60).plusMillis(1));
		alert.checkOldestWaitingEvent();
		assertThat(log.list).isEmpty();

		storeTransferBookedAt(NOW.minusSeconds(5 * 60));
		alert.checkOldestWaitingEvent();
		alert.checkOldestWaitingEvent();
		assertThat(log.list).singleElement().satisfies(line -> {
			assertThat(line.getLevel()).isEqualTo(Level.ERROR);
			assertThat(line.getFormattedMessage()).contains("5 minutes").contains("4 events");
		});

		jdbc.sql("UPDATE outbox_event SET published_at = :now").param("now", NOW.atOffset(ZoneOffset.UTC)).update();
		alert.checkOldestWaitingEvent();
		alert.checkOldestWaitingEvent();
		assertThat(log.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.INFO);
	}

	/**
	 * With steady bookings some event always waits, so the alert ends once none of them is late, and a second outage
	 * raises a new one (publish-journal-entries.md Rule 5, Q13).
	 */
	@Test
	void alertsAgainInASecondOutageAlthoughAnEventWasAlwaysWaiting() {
		storeTransferBookedAt(NOW.minusSeconds(5 * 60));
		alert.checkOldestWaitingEvent();
		jdbc.sql("UPDATE outbox_event SET published_at = :now").param("now", NOW.atOffset(ZoneOffset.UTC)).update();
		storeTransferBookedAt(NOW.minusSeconds(1));
		alert.checkOldestWaitingEvent();
		assertThat(log.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.INFO);

		storeTransferBookedAt(NOW.minusSeconds(5 * 60));
		alert.checkOldestWaitingEvent();
		assertThat(log.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.ERROR, Level.INFO, Level.ERROR);
	}

	/** Two events: 10.00 EUR from one account to another that held nothing. */
	private void storeTransferBookedAt(Instant bookedAt) {
		UUID from = UUID.randomUUID();
		UUID to = UUID.randomUUID();
		outbox.publish(
				new BookedEntry(UUID.randomUUID(), bookedAt,
						List.of(new BookedPosting(new Posting(from, new Money(-1000, Currency.EUR)), new Money(0, Currency.EUR)),
								new BookedPosting(new Posting(to, new Money(1000, Currency.EUR)), new Money(1000, Currency.EUR)))),
				new BookingSource("transfers-service", UUID.randomUUID().toString(), BookingKind.TRANSFER),
				Map.of(from, new LockedAccount(new Money(1000, Currency.EUR), AccountKind.CUSTOMER), to,
						new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER)));
	}

}
