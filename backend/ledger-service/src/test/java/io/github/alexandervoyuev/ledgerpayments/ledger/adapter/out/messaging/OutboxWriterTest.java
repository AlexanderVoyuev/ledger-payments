package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@DataJpaTest
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({ TestcontainersConfiguration.class, OutboxWriter.class })
class OutboxWriterTest {

	private final OutboxWriter outbox;

	private final JdbcClient jdbc;

	OutboxWriterTest(@Autowired OutboxWriter outbox, @Autowired JdbcClient jdbc) {
		this.outbox = outbox;
		this.jdbc = jdbc;
	}

	/** One event per posting, keyed by its account (publish-journal-entries.md Rule 1, Q1), in the order of the postings. */
	@Test
	void storesOneEventPerPostingOfABookedEntry() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		UUID fee = UUID.randomUUID();
		UUID e1 = UUID.randomUUID();

		publishT1(e1, anna, john, fee);

		assertThat(jdbc.sql("""
				SELECT event_key, payload ->> 'entryId' AS entry_id, (payload -> 'amountMinor')::bigint AS amount_minor,
				       payload ->> 'currency' AS currency
				FROM outbox_event ORDER BY seq""")
			.query((row, n) -> List.of(row.getObject("event_key", UUID.class), row.getString("entry_id"),
					row.getLong("amount_minor"), row.getString("currency")))
			.list()).containsExactly(List.of(anna, e1.toString(), -5050L, "EUR"),
					List.of(john, e1.toString(), 5000L, "EUR"), List.of(fee, e1.toString(), 50L, "EUR"));
	}

	/** Each event says what moved, on which kind of account and why, so nobody has to ask the ledger (Rule 2, Q4). */
	@Test
	void saysInEachEventWhatMovedOnWhichAccountAndWhy() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		UUID fee = UUID.randomUUID();

		publishT1(UUID.randomUUID(), anna, john, fee);

		assertThat(jdbc.sql("""
				SELECT payload ->> 'accountKind' AS account_kind, (payload -> 'balanceAfterMinor')::bigint AS balance_after,
				       (payload -> 'postingsInEntry')::int AS postings, payload ->> 'kind' AS kind,
				       payload ->> 'transferId' AS transfer_id, payload ->> 'bookedAt' AS booked_at
				FROM outbox_event ORDER BY seq""")
			.query((row, n) -> Arrays.asList(row.getString("account_kind"), row.getLong("balance_after"),
					row.getInt("postings"), row.getString("kind"), row.getString("transfer_id"), row.getString("booked_at")))
			.list()).containsExactly(List.of("CUSTOMER", 4950L, 3, "TRANSFER", "T1", "2026-12-25T10:15:30.123456Z"),
					List.of("CUSTOMER", 5000L, 3, "TRANSFER", "T1", "2026-12-25T10:15:30.123456Z"),
					List.of("FEE", 50L, 3, "TRANSFER", "T1", "2026-12-25T10:15:30.123456Z"));
	}

	/** A consumer finds the event's format by its type and version, so both are in the event itself (Rule 7, Q15). */
	@Test
	void namesTheTypeAndVersionOfEachEvent() {
		publishT1(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

		assertThat(jdbc.sql("SELECT payload ->> 'type' AS type, (payload -> 'version')::int AS version FROM outbox_event")
			.query((row, n) -> row.getString("type") + " " + row.getInt("version"))
			.list()).containsExactly("POSTING_BOOKED 1", "POSTING_BOOKED 1", "POSTING_BOOKED 1");
	}

	/** T1, booked as {@code e1}: Anna held 100.00 EUR and sends John 50.00 EUR, with a fee of 0.50 EUR. */
	private void publishT1(UUID e1, UUID anna, UUID john, UUID fee) {
		outbox.publish(
				new BookedEntry(e1, Instant.parse("2026-12-25T10:15:30.123456Z"),
						List.of(new BookedPosting(new Posting(anna, new Money(-5050, Currency.EUR)), new Money(4950, Currency.EUR)),
								new BookedPosting(new Posting(john, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR)),
								new BookedPosting(new Posting(fee, new Money(50, Currency.EUR)), new Money(50, Currency.EUR)))),
				new BookingSource("transfers-service", "T1", BookingKind.TRANSFER),
				Map.of(anna, new LockedAccount(new Money(10000, Currency.EUR), AccountKind.CUSTOMER), john,
						new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER), fee,
						new LockedAccount(new Money(0, Currency.EUR), AccountKind.FEE)));
	}

}
