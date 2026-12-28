package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InvalidCursorException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.PostingLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@DataJpaTest
@Import({ TestcontainersConfiguration.class, JournalPersistenceAdapter.class, AccountPersistenceAdapter.class })
@ExtendWith(LedgerInvariants.class)
class JournalPersistenceAdapterTest {

	private static final Instant BOOKED_AT = Instant.parse("2026-12-22T10:15:30Z");

	private static final Instant OPENED_AT = Instant.parse("2026-12-21T09:00:00Z");

	private final JournalPersistenceAdapter journal;

	private final AccountPersistenceAdapter accounts;

	private final TransactionTemplate transactions;

	private final JdbcClient jdbc;

	JournalPersistenceAdapterTest(@Autowired JournalPersistenceAdapter journal,
			@Autowired AccountPersistenceAdapter accounts, @Autowired PlatformTransactionManager transactionManager,
			@Autowired JdbcClient jdbc) {
		this.journal = journal;
		this.accounts = accounts;
		this.transactions = new TransactionTemplate(transactionManager);
		this.jdbc = jdbc;
	}

	@Test
	void storesTheEntryItsPostingsWithTheBalanceAfterEachAndTheNewBalances() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		jdbc.sql("UPDATE account SET balance_minor = 5050 WHERE id = :id").param("id", anna).update();
		UUID entryId = UUID.randomUUID();

		saveClaimed(new BookedEntry(entryId, BOOKED_AT,
				List.of(new BookedPosting(new Posting(anna, new Money(-5000, Currency.EUR)), new Money(50, Currency.EUR)),
						new BookedPosting(new Posting(john, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR)))));

		assertThat(jdbc.sql("SELECT count(*) FROM journal_entry WHERE id = :id").param("id", entryId).query(Long.class).single())
			.isEqualTo(1L);
		assertThat(jdbc.sql("""
				SELECT account_id, amount_minor, currency, balance_after_minor FROM posting WHERE entry_id = :entryId
				""").param("entryId", entryId).query().listOfRows())
			.containsExactlyInAnyOrder(
					Map.of("account_id", anna, "amount_minor", -5000L, "currency", "EUR", "balance_after_minor", 50L),
					Map.of("account_id", john, "amount_minor", 5000L, "currency", "EUR", "balance_after_minor", 5000L));
		assertThat(balanceMinor(anna)).isEqualTo(50L);
		assertThat(balanceMinor(john)).isEqualTo(5000L);
	}

	/**
	 * The database's own safeguard for Rule 2 (book-journal-entry.md): a posting is in its account's currency, even if
	 * the service misses it. This entry sums to zero in EUR, and SETTLEMENT may go below zero, so nothing else stops it
	 * from booking 50.00 EUR into a USD account.
	 */
	@Test
	void neverStoresAPostingInAnotherCurrencyThanItsAccount() {
		UUID settlement = jdbc.sql("SELECT id FROM account WHERE kind = 'SETTLEMENT' AND currency = 'EUR'")
			.query(UUID.class)
			.single();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.USD, 0, OPENED_AT));
		BookedEntry intoUsd = new BookedEntry(UUID.randomUUID(), BOOKED_AT,
				List.of(new BookedPosting(new Posting(settlement, new Money(-5000, Currency.EUR)), new Money(-5000, Currency.EUR)),
						new BookedPosting(new Posting(john, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR))));

		assertThatThrownBy(() -> saveClaimed(intoUsd)).rootCause().hasMessageContaining("posting_in_account_currency");
	}

	/**
	 * A caller's request id is booked at most once (book-journal-entry.md Rule 5, Q9): the first claim keeps it with its
	 * entry and the time it was booked, and a second claim of the same id finds it taken and stores nothing.
	 */
	@Test
	void claimsACallersRequestIdOnlyOnce() {
		BookingSource t1 = new BookingSource("transfers-service", "T1", BookingKind.TRANSFER);
		UUID e1 = UUID.randomUUID();
		Instant bookedAt = Instant.parse("2026-12-22T10:15:30.123456Z");

		assertThat(journal.claim(e1, t1, bookedAt)).isTrue();
		assertThat(journal.claim(UUID.randomUUID(), t1, bookedAt.plusSeconds(1))).isFalse();

		assertThat(jdbc.sql("SELECT id, kind, booked_at FROM journal_entry WHERE source = :source AND source_id = :sourceId")
			.param("source", "transfers-service")
			.param("sourceId", "T1")
			.query((row, n) -> List.of(row.getObject("id", UUID.class), row.getString("kind"),
					row.getObject("booked_at", OffsetDateTime.class).toInstant()))
			.list()).containsExactly(List.of(e1, "TRANSFER", bookedAt));
	}

	/**
	 * A retry gets the entry its first request booked, as it was then (book-journal-entry.md Rule 5): the same id, the
	 * same time to the microsecond, and every posting with its balance after it, in the order it was booked. Anna is
	 * booked first although her id sorts after John's, so an order by account id would put John first.
	 */
	@Test
	void readsTheEntryBookedForARequestIdBackAsItWasBooked() {
		List<String> ids = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString()).stream().sorted().toList();
		UUID john = UUID.fromString(ids.get(0));
		UUID anna = UUID.fromString(ids.get(1));
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		fundFromSettlement(anna, 10100);
		BookingSource t1 = new BookingSource("transfers-service", UUID.randomUUID().toString(), BookingKind.TRANSFER);
		UUID e1 = UUID.randomUUID();
		Instant bookedAt = Instant.parse("2026-12-22T10:15:30.123456Z");
		JournalEntry entry = new JournalEntry(List.of(new Posting(anna, new Money(-5050, Currency.EUR)),
				new Posting(john, new Money(5050, Currency.EUR))));
		journal.claim(e1, t1, bookedAt);
		journal.save(entry.book(e1, bookedAt, journal.lockAccounts(entry.accountIds()), Booker.SERVICE));

		assertThat(journal.findBooked(t1)).isEqualTo(new BookedEntry(e1, bookedAt,
				List.of(new BookedPosting(new Posting(anna, new Money(-5050, Currency.EUR)), new Money(5050, Currency.EUR)),
						new BookedPosting(new Posting(john, new Money(5050, Currency.EUR)), new Money(5050, Currency.EUR)))));
	}

	/**
	 * Newest first is the order the postings changed the account's balance, not the order of their bookings' times
	 * (posting-history.md Rule 1, Q1). A booking takes its time before it locks (ADR 9), so T1 here took the earlier time
	 * and still changed Anna's balance after T2: its line comes first, with the balance after it, 70.00 EUR.
	 */
	@Test
	void readsAnAccountsPostingsNewestFirstInTheOrderTheyChangedItsBalance() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		UUID maria = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(maria, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		fundFromSettlement(anna, 10000);
		JournalEntry t1 = new JournalEntry(List.of(new Posting(anna, new Money(-1000, Currency.EUR)),
				new Posting(john, new Money(1000, Currency.EUR))));
		JournalEntry t2 = new JournalEntry(List.of(new Posting(anna, new Money(-2000, Currency.EUR)),
				new Posting(maria, new Money(2000, Currency.EUR))));
		Instant t1BookedAt = BOOKED_AT.plusSeconds(1);
		Instant t2BookedAt = BOOKED_AT.plusSeconds(2);

		book(t2, t2BookedAt);
		book(t1, t1BookedAt);

		assertThat(journal.findNewestFirst(anna, Optional.empty(), 50)).extracting(PostingLine::posting).containsExactly(
				new BookedPosting(new Posting(anna, new Money(-1000, Currency.EUR)), new Money(7000, Currency.EUR)),
				new BookedPosting(new Posting(anna, new Money(-2000, Currency.EUR)), new Money(8000, Currency.EUR)),
				new BookedPosting(new Posting(anna, new Money(10000, Currency.EUR)), new Money(10000, Currency.EUR)));
	}

	/**
	 * Each line carries the booking that made it: its entry, its time, and who booked it with which id and kind
	 * (posting-history.md Rule 2). The transfer's id is kept as the caller sent it (Q10).
	 */
	@Test
	void readsWhatBookedEachPostingOnTheAccount() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		UUID settlement = jdbc.sql("SELECT id FROM account WHERE kind = 'SETTLEMENT' AND currency = 'EUR'")
			.query(UUID.class)
			.single();
		BookingSource funding = new BookingSource("officer-1", "officer-request-42", BookingKind.FIRST_MONEY);
		BookingSource transfer = new BookingSource("transfers-service", "T-42", BookingKind.TRANSFER);
		Instant transferredAt = BOOKED_AT.plusSeconds(1);

		UUID fundingEntry = book(new JournalEntry(List.of(new Posting(settlement, new Money(-10000, Currency.EUR)),
				new Posting(anna, new Money(10000, Currency.EUR)))), funding, BOOKED_AT, Booker.OFFICER);
		UUID transferEntry = book(new JournalEntry(List.of(new Posting(anna, new Money(-5000, Currency.EUR)),
				new Posting(john, new Money(5000, Currency.EUR)))), transfer, transferredAt, Booker.SERVICE);

		assertThat(journal.findNewestFirst(anna, Optional.empty(), 50)).containsExactly(
				new PostingLine(transferEntry, transferredAt, transfer,
						new BookedPosting(new Posting(anna, new Money(-5000, Currency.EUR)), new Money(5000, Currency.EUR))),
				new PostingLine(fundingEntry, BOOKED_AT, funding,
						new BookedPosting(new Posting(anna, new Money(10000, Currency.EUR)), new Money(10000, Currency.EUR))));
	}

	/**
	 * A page starts after the cursor's posting and reads at most the lines asked for (posting-history.md Rule 4), so
	 * paging neither skips nor repeats a posting. John's postings are booked in between, and never show on Anna's pages.
	 */
	@Test
	void readsAtMostTheLinesAskedForStartingAfterTheCursorsPosting() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		fundFromSettlement(anna, 10000);
		fundFromSettlement(john, 10000);
		book(new JournalEntry(List.of(new Posting(anna, new Money(-1000, Currency.EUR)),
				new Posting(john, new Money(1000, Currency.EUR)))), BOOKED_AT.plusSeconds(1));
		book(new JournalEntry(List.of(new Posting(anna, new Money(-2000, Currency.EUR)),
				new Posting(john, new Money(2000, Currency.EUR)))), BOOKED_AT.plusSeconds(2));
		List<PostingLine> firstPage = journal.findNewestFirst(anna, Optional.empty(), 2);
		HistoryCursor afterP2 = new HistoryCursor(anna, firstPage.getLast().entryId());

		List<PostingLine> nextPage = journal.findNewestFirst(anna, Optional.of(afterP2), 2);

		assertThat(firstPage).extracting(PostingLine::posting).containsExactly(
				new BookedPosting(new Posting(anna, new Money(-2000, Currency.EUR)), new Money(7000, Currency.EUR)),
				new BookedPosting(new Posting(anna, new Money(-1000, Currency.EUR)), new Money(9000, Currency.EUR)));
		assertThat(nextPage).extracting(PostingLine::posting).containsExactly(
				new BookedPosting(new Posting(anna, new Money(10000, Currency.EUR)), new Money(10000, Currency.EUR)));
	}

	/**
	 * A cursor that names Anna's account and an entry with no posting on it is not one this service gave (posting-history.md
	 * Rule 4). An empty page would look like the end of her history.
	 */
	@Test
	void refusesACursorWhoseEntryHasNoPostingOnTheAccount() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		fundFromSettlement(anna, 10000);
		fundFromSettlement(john, 10000);
		UUID johnsEntry = journal.findNewestFirst(john, Optional.empty(), 1).getFirst().entryId();

		assertThatExceptionOfType(InvalidCursorException.class)
			.isThrownBy(() -> journal.findNewestFirst(anna, Optional.of(new HistoryCursor(anna, johnsEntry)), 50));
	}

	/**
	 * A booking refuses a closed account (book-journal-entry.md Rule 2, close-account.md Rule 3), so the lock reads
	 * whether each account is still open, and since when it is closed.
	 */
	@Test
	void locksAClosedAccountAsClosed() {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		Instant closedAt = Instant.parse("2026-12-21T10:00:00Z");
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT).close(closedAt));

		Map<UUID, LockedAccount> locked = journal.lockAccounts(List.of(anna, john));

		assertThat(locked).containsExactlyInAnyOrderEntriesOf(Map.of(
				anna, new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER, new AccountStatus.Open()),
				john, new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER, new AccountStatus.Closed(closedAt))));
	}

	/**
	 * SETTLEMENT is the bank's link to the outside world, so funding a customer takes it below zero (book-journal-entry.md
	 * Rule 3, Q6): the migration creates it, and the database's safeguard against a negative balance lets it through.
	 */
	@Test
	void storesASettlementBalanceBelowZero() {
		UUID settlement = jdbc.sql("SELECT id FROM account WHERE kind = 'SETTLEMENT' AND currency = 'EUR'")
			.query(UUID.class)
			.single();
		UUID anna = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));

		saveClaimed(new BookedEntry(UUID.randomUUID(), BOOKED_AT,
				List.of(new BookedPosting(new Posting(settlement, new Money(-10000, Currency.EUR)), new Money(-10000, Currency.EUR)),
						new BookedPosting(new Posting(anna, new Money(10000, Currency.EUR)), new Money(10000, Currency.EUR)))));

		assertThat(balanceMinor(settlement)).isEqualTo(-10000L);
		assertThat(balanceMinor(anna)).isEqualTo(10000L);
	}

	/**
	 * The database's own safeguard (CLAUDE.md rule 1): an entry whose postings do not sum to zero is refused when the
	 * transaction commits, even if the service misses it, and nothing of it stays. It is checked at commit, because the
	 * postings of one entry are written one at a time.
	 */
	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void refusesToCommitAnEntryWhosePostingsDoNotSumToZero() {
		// The accounts are committed and stay; nobody else uses them.
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		inTransaction(() -> {
			accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
			accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
			fundFromSettlement(anna, 5050);
			return null;
		});
		UUID entryId = UUID.randomUUID();
		BookedEntry unbalanced = new BookedEntry(entryId, BOOKED_AT,
				List.of(new BookedPosting(new Posting(anna, new Money(-5000, Currency.EUR)), new Money(50, Currency.EUR)),
						new BookedPosting(new Posting(john, new Money(4999, Currency.EUR)), new Money(4999, Currency.EUR))));

		assertThatThrownBy(() -> inTransaction(() -> {
			saveClaimed(unbalanced);
			return null;
		})).rootCause().hasMessageContaining("The postings of entry " + entryId + " do not sum to zero in EUR");

		assertThat(jdbc.sql("SELECT count(*) FROM journal_entry WHERE id = :id").param("id", entryId).query(Long.class).single())
			.isEqualTo(0L);
		assertThat(balanceMinor(anna)).isEqualTo(5050L);
		assertThat(balanceMinor(john)).isEqualTo(0L);
	}

	/**
	 * The database's own safeguard (CLAUDE.md rule 2, book-journal-entry.md Q8): the service's own role may add entries
	 * and postings, never change or delete them. A correction is a new entry.
	 */
	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', textBlock = """
			# change to a stored entry                                          | table
			UPDATE posting SET amount_minor = 4999 WHERE entry_id = :entryId    | posting
			DELETE FROM posting WHERE entry_id = :entryId                       | posting
			UPDATE journal_entry SET id = id WHERE id = :entryId                | journal_entry
			DELETE FROM journal_entry WHERE id = :entryId                       | journal_entry
			""")
	void neverLetsTheServiceChangeOrDeleteAStoredEntry(String change, String table) {
		UUID anna = UUID.randomUUID();
		UUID john = UUID.randomUUID();
		accounts.save(Account.open(anna, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		accounts.save(Account.open(john, UUID.randomUUID(), Currency.EUR, 0, OPENED_AT));
		jdbc.sql("UPDATE account SET balance_minor = 5050 WHERE id = :id").param("id", anna).update();
		UUID entryId = UUID.randomUUID();
		saveClaimed(new BookedEntry(entryId, BOOKED_AT,
				List.of(new BookedPosting(new Posting(anna, new Money(-5000, Currency.EUR)), new Money(50, Currency.EUR)),
						new BookedPosting(new Posting(john, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR)))));

		assertThatThrownBy(() -> jdbc.sql(change).param("entryId", entryId).update()).rootCause()
			.hasMessageContaining("permission denied for table " + table);
	}

	/**
	 * The database's own safeguard for the order of an account's postings (ADR 10): their numbers are always generated,
	 * never set by the service, unique, and handed out one at a time. With a larger cache each session would hold back a
	 * block of numbers, and a later posting could take a smaller one.
	 */
	@Test
	void numbersPostingsItselfOneAtATime() {
		assertThat(jdbc.sql("""
				SELECT is_identity, identity_generation FROM information_schema.columns
				WHERE table_name = 'posting' AND column_name = 'seq'
				""").query().singleRow()).isEqualTo(Map.of("is_identity", "YES", "identity_generation", "ALWAYS"));
		assertThat(jdbc.sql("""
				SELECT pg_get_constraintdef(oid) FROM pg_constraint
				WHERE conrelid = 'posting'::regclass AND conname = 'posting_seq_unique'
				""").query(String.class).single()).isEqualTo("UNIQUE (seq)");
		assertThat(jdbc.sql("""
				SELECT seqcache FROM pg_sequence WHERE seqrelid = pg_get_serial_sequence('posting', 'seq')::regclass
				""").query(Long.class).single()).isEqualTo(1L);
	}

	/**
	 * Every booking locks its accounts in PostgreSQL's order of their ids, whatever order its postings name them in, so
	 * two bookings never wait for each other in a circle. Another transaction holds the smaller id: the booking must wait
	 * there before it has locked the larger one.
	 */
	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void locksTheAccountsInTheOrderOfTheirIdsWhateverOrderTheyAreNamedIn() throws Exception {
		// Committed and stays, so it belongs to a customer no other test uses. UUID.compareTo puts 80000000… first,
		// because it compares signed numbers; PostgreSQL puts 7fffffff… first, the order of the ids' text.
		UUID owner = UUID.randomUUID();
		UUID larger = UUID.fromString("80000000-0000-4000-8000-0000000000b1");
		UUID smaller = UUID.fromString("7fffffff-0000-4000-8000-0000000000b2");
		inTransaction(() -> {
			accounts.save(Account.open(larger, owner, Currency.EUR, 0, OPENED_AT));
			accounts.save(Account.open(smaller, owner, Currency.EUR, 1, OPENED_AT));
			fundFromSettlement(larger, 5050);
			return null;
		});
		CountDownLatch smallerHeld = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		try (ExecutorService clients = Executors.newFixedThreadPool(2)) {
			try {
				Future<?> other = clients.submit(() -> inTransaction(() -> {
					lock(smaller, "FOR UPDATE");
					smallerHeld.countDown();
					return awaitRelease(release);
				}));
				assertThat(smallerHeld.await(10, SECONDS)).isTrue();
				Future<Map<UUID, LockedAccount>> booking = clients
					.submit(() -> inTransaction(() -> journal.lockAccounts(List.of(larger, smaller))));
				awaitATransactionWaitingForALock();

				// The booking waits at the smaller id, so the larger one is still free.
				assertThatCode(() -> inTransaction(() -> lock(larger, "FOR UPDATE NOWAIT"))).doesNotThrowAnyException();

				release.countDown();
				other.get(10, SECONDS);
				assertThat(booking.get(10, SECONDS))
					.isEqualTo(Map.of(larger, new LockedAccount(new Money(5050, Currency.EUR), AccountKind.CUSTOMER), smaller,
							new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER)));
			}
			finally {
				release.countDown();
			}
		}
	}

	/** Stores an entry as a booking does: it claims a transfer's request id first, which creates the entry (Rule 5). */
	private void saveClaimed(BookedEntry entry) {
		journal.claim(entry.id(), new BookingSource("transfers-service", UUID.randomUUID().toString(), BookingKind.TRANSFER),
				entry.bookedAt());
		journal.save(entry);
	}

	/** Books a transfer as the service does: claims its id at {@code bookedAt}, then locks, checks and saves. */
	private void book(JournalEntry entry, Instant bookedAt) {
		book(entry, new BookingSource("transfers-service", UUID.randomUUID().toString(), BookingKind.TRANSFER), bookedAt,
				Booker.SERVICE);
	}

	/** Books as {@code booker} for {@code source}, and returns the new entry's id. */
	private UUID book(JournalEntry entry, BookingSource source, Instant bookedAt, Booker booker) {
		UUID entryId = UUID.randomUUID();
		journal.claim(entryId, source, bookedAt);
		journal.save(entry.book(entryId, bookedAt, journal.lockAccounts(entry.accountIds()), booker));
		return entryId;
	}

	/**
	 * Funds an account as a bank officer does, with an entry from SETTLEMENT, so a balance this test commits is the sum of
	 * its postings (book-journal-entry.md Rule 4). Runs in the caller's transaction, under the booking's own lock.
	 */
	private void fundFromSettlement(UUID accountId, long amountMinor) {
		UUID settlement = jdbc.sql("SELECT id FROM account WHERE kind = 'SETTLEMENT' AND currency = 'EUR'")
			.query(UUID.class)
			.single();
		JournalEntry funding = new JournalEntry(List.of(new Posting(settlement, new Money(-amountMinor, Currency.EUR)),
				new Posting(accountId, new Money(amountMinor, Currency.EUR))));
		UUID entryId = UUID.randomUUID();
		journal.claim(entryId, new BookingSource("officer", UUID.randomUUID().toString(), BookingKind.FIRST_MONEY), BOOKED_AT);
		journal.save(funding.book(entryId, BOOKED_AT, journal.lockAccounts(funding.accountIds()), Booker.OFFICER));
	}

	private long balanceMinor(UUID accountId) {
		return jdbc.sql("SELECT balance_minor FROM account WHERE id = :id").param("id", accountId).query(Long.class).single();
	}

	private Object lock(UUID id, String lockClause) {
		return jdbc.sql("SELECT id FROM account WHERE id = :id " + lockClause).param("id", id).query().singleValue();
	}

	private <T> T inTransaction(Supplier<T> work) {
		return transactions.execute(status -> work.get());
	}

	private static boolean awaitRelease(CountDownLatch release) {
		try {
			return release.await(10, SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	/** Polls the server until some transaction waits for a row lock, or fails after ten seconds. */
	private void awaitATransactionWaitingForALock() {
		await("a booking waiting for a lock").atMost(Duration.ofSeconds(10))
			.pollDelay(Duration.ZERO)
			.pollInterval(Duration.ofMillis(10))
			.until(() -> jdbc
				.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")
				.query(Long.class)
				.single() > 0);
	}

}
