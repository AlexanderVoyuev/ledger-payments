package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.JournalRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JournalPersistenceAdapter implements JournalRepository {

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
		List<StoredPosting> rows = jdbc.sql("""
				SELECT e.id, e.booked_at, p.account_id, p.amount_minor, p.currency, p.balance_after_minor
				FROM journal_entry e JOIN posting p ON p.entry_id = e.id
				WHERE e.source = :source AND e.source_id = :sourceId AND e.kind = :kind
				ORDER BY p.position""")
			.param("source", source.caller())
			.param("sourceId", source.callerId())
			.param("kind", source.kind().name())
			.query((row, n) -> {
				Currency currency = Currency.valueOf(row.getString("currency"));
				return new StoredPosting(row.getObject("id", UUID.class),
						row.getObject("booked_at", OffsetDateTime.class).toInstant(),
						new BookedPosting(new Posting(row.getObject("account_id", UUID.class),
								new Money(row.getLong("amount_minor"), currency)),
								new Money(row.getLong("balance_after_minor"), currency)));
			})
			.list();
		StoredPosting first = rows.getFirst();
		return new BookedEntry(first.entryId(), first.bookedAt(), rows.stream().map(StoredPosting::posting).toList());
	}

	/** One row of a stored entry: the entry's id and time, with one of its postings. */
	private record StoredPosting(UUID entryId, Instant bookedAt, BookedPosting posting) {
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
