package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.JournalRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.PostingHistoryRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.EntryNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InvalidCursorException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.PostingLine;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JournalPersistenceAdapter implements JournalRepository, PostingHistoryRepository {

	/** What {@link #postingLine} reads: a posting {@code p} joined to its entry {@code e}. */
	private static final String POSTING_LINE_COLUMNS = """
			SELECT e.id, e.booked_at, e.source, e.source_id, e.kind,
			       p.account_id, p.amount_minor, p.currency, p.balance_after_minor
			""";

	private final JdbcClient jdbc;

	JournalPersistenceAdapter(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * One query, sorted in SQL: PostgreSQL locks the rows as the sort returns them, in the order of the {@code uuid} type,
	 * which is the order of the ids' text. Never sort the ids with {@code UUID.compareTo}: it compares signed numbers, so
	 * two pieces of code could lock in different orders and deadlock. An unknown id is left out of the answer.
	 */
	@Override
	public Map<UUID, LockedAccount> lockAccounts(Collection<UUID> accountIds) {
		Map<UUID, LockedAccount> accounts = new HashMap<>();
		jdbc.sql("""
				SELECT id, balance_minor, currency, kind, status, closed_at FROM account
				WHERE id IN (:ids) ORDER BY id FOR UPDATE""")
			.param("ids", accountIds)
			.query(row -> {
				UUID id = row.getObject("id", UUID.class);
				OffsetDateTime closedAt = row.getObject("closed_at", OffsetDateTime.class);
				accounts.put(id,
						new LockedAccount(new Money(row.getLong("balance_minor"), Currency.valueOf(row.getString("currency"))),
								AccountKind.valueOf(row.getString("kind")), AccountEntity.accountStatus(id,
										row.getString("status"), closedAt == null ? null : closedAt.toInstant())));
			});
		return accounts;
	}

	@Override
	public boolean claim(UUID entryId, BookingSource source, Instant bookedAt) {
		return jdbc.sql("""
				INSERT INTO journal_entry (id, source, source_id, kind, booked_at)
				VALUES (:id, :source, :sourceId, :kind, :bookedAt)
				ON CONFLICT (source, source_id, kind) DO NOTHING""")
			.param("id", entryId)
			.param("source", source.caller())
			.param("sourceId", source.callerId())
			.param("kind", source.kind().name())
			.param("bookedAt", bookedAt.atOffset(ZoneOffset.UTC))
			.update() == 1;
	}

	@Override
	public BookedEntry findBooked(BookingSource source) {
		List<PostingLine> rows = jdbc.sql(POSTING_LINE_COLUMNS + """
				FROM journal_entry e JOIN posting p ON p.entry_id = e.id
				WHERE e.source = :source AND e.source_id = :sourceId AND e.kind = :kind
				ORDER BY p.position""")
			.param("source", source.caller())
			.param("sourceId", source.callerId())
			.param("kind", source.kind().name())
			.query((row, n) -> postingLine(row))
			.list();
		if (rows.isEmpty()) {
			throw new EntryNotFoundException(source);
		}
		PostingLine first = rows.getFirst();
		return new BookedEntry(first.entryId(), first.bookedAt(), rows.stream().map(PostingLine::posting).toList());
	}

	/**
	 * Ordered by {@code seq}, the order the postings changed the balance, never by {@code booked_at} (ADR 10). A keyset
	 * query, never an offset: a page after a cursor starts below its posting's {@code seq}, so postings booked meanwhile
	 * are neither skipped nor repeated (Rule 4).
	 */
	@Override
	public List<PostingLine> findNewestFirst(UUID accountId, Optional<HistoryCursor> after, int limit) {
		Optional<Long> afterSeq = after.map(cursor -> seqOf(accountId, cursor.entryId()));
		String belowCursor = afterSeq.isPresent() ? """
				AND p.seq < :afterSeq
				""" : "";
		JdbcClient.StatementSpec query = jdbc.sql(POSTING_LINE_COLUMNS + """
				FROM posting p JOIN journal_entry e ON e.id = p.entry_id
				WHERE p.account_id = :accountId
				""" + belowCursor + """
				ORDER BY p.seq DESC LIMIT :limit""")
			.param("accountId", accountId)
			.param("limit", limit);
		afterSeq.ifPresent(seq -> query.param("afterSeq", seq));
		return query.query((row, n) -> postingLine(row)).list();
	}

	/** Where the entry's posting stands in the account's history. An entry without one there gave no cursor (Rule 4). */
	private long seqOf(UUID accountId, UUID entryId) {
		return jdbc.sql("SELECT seq FROM posting WHERE account_id = :accountId AND entry_id = :entryId")
			.param("accountId", accountId)
			.param("entryId", entryId)
			.query(Long.class)
			.optional()
			.orElseThrow(InvalidCursorException::new);
	}

	/** One posting row: its account, its amount and the balance after it, all in the posting's currency. */
	private static BookedPosting bookedPosting(ResultSet row) throws SQLException {
		Currency currency = Currency.valueOf(row.getString("currency"));
		return new BookedPosting(new Posting(row.getObject("account_id", UUID.class),
				new Money(row.getLong("amount_minor"), currency)), new Money(row.getLong("balance_after_minor"), currency));
	}

	/** One posting row joined to its entry: the entry's id, time and source, with the posting. */
	private static PostingLine postingLine(ResultSet row) throws SQLException {
		return new PostingLine(row.getObject("id", UUID.class), row.getObject("booked_at", OffsetDateTime.class).toInstant(),
				new BookingSource(row.getString("source"), row.getString("source_id"),
						BookingKind.valueOf(row.getString("kind"))),
				bookedPosting(row));
	}

	/** Runs inside the booking's transaction, after {@link #lockAccounts} locked every account it writes. */
	@Override
	public void save(BookedEntry entry) {
		List<BookedPosting> postings = entry.postings();
		for (int position = 0; position < postings.size(); position++) {
			BookedPosting booked = postings.get(position);
			insertPosting(entry.id(), position, booked);
			setBalance(booked.posting().accountId(), booked.balanceAfter());
		}
	}

	private void insertPosting(UUID entryId, int position, BookedPosting booked) {
		jdbc.sql("""
				INSERT INTO posting (entry_id, position, account_id, amount_minor, currency, balance_after_minor)
				VALUES (:entryId, :position, :accountId, :amountMinor, :currency, :balanceAfterMinor)
				""")
			.param("entryId", entryId)
			.param("position", position)
			.param("accountId", booked.posting().accountId())
			.param("amountMinor", booked.posting().amount().amountMinor())
			.param("currency", booked.posting().amount().currency().name())
			.param("balanceAfterMinor", booked.balanceAfter().amountMinor())
			.update();
	}

	private void setBalance(UUID accountId, Money balance) {
		jdbc.sql("UPDATE account SET balance_minor = :balanceMinor WHERE id = :id")
			.param("balanceMinor", balance.amountMinor())
			.param("id", accountId)
			.update();
	}

}
