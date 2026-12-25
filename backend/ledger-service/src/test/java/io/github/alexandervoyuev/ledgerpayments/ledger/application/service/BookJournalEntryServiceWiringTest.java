package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestTokens;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.MissingPermissionException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The booking use case wired to the real database: it books in one transaction that commits, so the database's
 * safeguards, the deferred zero-sum check among them, judge every entry. The same configuration as the acceptance
 * tests, so it shares their context and database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class BookJournalEntryServiceWiringTest {

	private static final Instant OPENED_AT = Instant.parse("2026-12-21T09:00:00Z");

	private final BookJournalEntryUseCase booking;

	private final AccountRepository accounts;

	private final JdbcClient jdbc;

	/** The database's owner, who may change its tables; the service, and {@link #jdbc}, may not. */
	private final JdbcClient owner;

	BookJournalEntryServiceWiringTest(@Autowired BookJournalEntryUseCase booking, @Autowired AccountRepository accounts,
			@Autowired JdbcClient jdbc, @Autowired PostgreSQLContainer postgres) {
		this.booking = booking;
		this.accounts = accounts;
		this.jdbc = jdbc;
		this.owner = JdbcClient.create(
				new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
	}

	@Test
	void commitsABalancedEntryPastTheDatabasesZeroSumCheck() {
		// Committed and stays, so they belong to customers no other test uses. A bank officer funds Anna from SETTLEMENT,
		// so her balance is the sum of her postings (Rule 4).
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		booking.book(new JournalEntry(List.of(new Posting(settlementEur(), new Money(-5050, Currency.EUR)),
				new Posting(anna, new Money(5050, Currency.EUR)))),
				new BookingSource("officer", UUID.randomUUID().toString(), BookingKind.FIRST_MONEY), Booker.OFFICER);

		BookedEntry booked = booking.book(new JournalEntry(List.of(new Posting(anna, new Money(-5000, Currency.EUR)),
				new Posting(john, new Money(5000, Currency.EUR)))), aTransfer(), Booker.SERVICE).entry();

		assertThat(jdbc.sql("SELECT account_id, amount_minor, balance_after_minor FROM posting WHERE entry_id = :entryId")
			.param("entryId", booked.id())
			.query()
			.listOfRows()).containsExactlyInAnyOrder(
					Map.of("account_id", anna, "amount_minor", -5000L, "balance_after_minor", 50L),
					Map.of("account_id", john, "amount_minor", 5000L, "balance_after_minor", 5000L));
		assertThat(balanceMinor(anna)).isEqualTo(50L);
		assertThat(balanceMinor(john)).isEqualTo(5000L);
	}

	/**
	 * Only a bank officer books to or from SETTLEMENT (book-journal-entry.md Rule 7, Q12): a service that may book
	 * transfers is refused, and nothing of the entry is stored. The kind is read under the booking's lock.
	 */
	@Test
	void refusesAServiceABookingFromSettlement() {
		UUID settlement = settlementEur();
		long settlementBefore = balanceMinor(settlement);
		UUID anna = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		JournalEntry funding = new JournalEntry(List.of(new Posting(settlement, new Money(-10000, Currency.EUR)),
				new Posting(anna, new Money(10000, Currency.EUR))));

		assertThatExceptionOfType(MissingPermissionException.class).isThrownBy(() -> booking.book(funding, aTransfer(), Booker.SERVICE))
			.withMessage("Only a bank officer books to or from SETTLEMENT");
		assertThat(balanceMinor(anna)).isEqualTo(0L);
		assertThat(balanceMinor(settlement)).isEqualTo(settlementBefore);
		assertThat(jdbc.sql("SELECT count(*) FROM posting WHERE account_id = :id").param("id", anna).query(Long.class).single())
			.isEqualTo(0L);
	}

	/**
	 * An entry and its events are stored together or not at all (publish-journal-entries.md Rule 1). The database refuses
	 * John's event here, after Anna's was stored, so the booking fails halfway through its events and leaves nothing.
	 */
	@Test
	void booksNothingWhenAnEventCannotBeStored() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		booking.book(new JournalEntry(List.of(new Posting(settlementEur(), new Money(-5000, Currency.EUR)),
				new Posting(anna, new Money(5000, Currency.EUR)))),
				new BookingSource("officer", UUID.randomUUID().toString(), BookingKind.FIRST_MONEY), Booker.OFFICER);
		BookingSource t1 = aTransfer();
		owner.sql("ALTER TABLE outbox_event ADD CONSTRAINT refuses_john CHECK (event_key <> '%s')".formatted(john)).update();

		try {
			assertThatThrownBy(() -> booking.book(new JournalEntry(List.of(new Posting(anna, new Money(-5000, Currency.EUR)),
					new Posting(john, new Money(5000, Currency.EUR)))), t1, Booker.SERVICE))
				.rootCause().hasMessageContaining("refuses_john");
		}
		finally {
			owner.sql("ALTER TABLE outbox_event DROP CONSTRAINT refuses_john").update();
		}

		assertThat(balanceMinor(anna)).isEqualTo(5000L);
		assertThat(balanceMinor(john)).isEqualTo(0L);
		assertThat(jdbc.sql("SELECT count(*) FROM journal_entry WHERE source_id = :id").param("id", t1.callerId())
			.query(Long.class).single()).isEqualTo(0L);
		// Anna's only event is the one of her first money.
		assertThat(jdbc.sql("SELECT (payload -> 'amountMinor')::bigint FROM outbox_event WHERE event_key = :id")
			.param("id", anna).query(Long.class).list()).containsExactly(5000L);
	}

	/** transfers-service's request to book a transfer no other test books. */
	private static BookingSource aTransfer() {
		return new BookingSource("transfers-service", UUID.randomUUID().toString(), BookingKind.TRANSFER);
	}

	/** The EUR settlement account, created by a migration (Q5). */
	private UUID settlementEur() {
		return jdbc.sql("SELECT id FROM account WHERE kind = 'SETTLEMENT' AND currency = 'EUR'").query(UUID.class).single();
	}

	private long balanceMinor(UUID accountId) {
		return jdbc.sql("SELECT balance_minor FROM account WHERE id = :id").param("id", accountId).query(Long.class).single();
	}

}
