package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.EntryNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;

public interface JournalRepository {

	/**
	 * These accounts' balances and kinds, held until this transaction ends. Locks them in account-id order, the order every
	 * booking and every close uses, so two transactions never wait for each other in a circle.
	 */
	Map<UUID, LockedAccount> lockAccounts(Collection<UUID> accountIds);

	/**
	 * Claims the caller's request id for a new entry booked at {@code bookedAt}, unless it is claimed already. A claim
	 * another transaction has made waits for that transaction to end.
	 */
	boolean claim(UUID entryId, BookingSource source, Instant bookedAt);

	/**
	 * The entry booked for {@code source}.
	 * @throws EntryNotFoundException if none was
	 */
	BookedEntry findBooked(BookingSource source);

	/** Stores the entry and its postings, each with the balance after it, and those balances as the accounts' own. */
	void save(BookedEntry entry);

}
