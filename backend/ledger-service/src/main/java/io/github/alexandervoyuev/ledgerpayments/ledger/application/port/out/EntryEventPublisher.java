package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;

public interface EntryEventPublisher {

	/**
	 * Has the entry published, one event per posting, if and only if this transaction commits
	 * (publish-journal-entries.md Rule 1).
	 * @param source what booked it
	 * @param accounts the accounts it posts to, as they were locked for it
	 */
	void publish(BookedEntry entry, BookingSource source, Map<UUID, LockedAccount> accounts);

}
