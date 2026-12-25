package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.EntryEventPublisher;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.JournalRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.LockedAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BookJournalEntryService implements BookJournalEntryUseCase {

	private final JournalRepository journal;

	private final EntryEventPublisher events;

	private final Clock clock;

	BookJournalEntryService(JournalRepository journal, EntryEventPublisher events, Clock clock) {
		this.journal = journal;
		this.events = events;
		this.clock = clock;
	}

	/**
	 * Checks that the booker may book this kind (Q21), claims the caller's request id, then locks, books, saves and has
	 * the entry published, in one transaction, so money moves all or nothing and at most once per request (ADR 9), and an
	 * entry and its events are stored together or not at all (publish-journal-entries.md Rule 1). A refusal rolls the
	 * claim back with everything else, so it is not remembered. A request whose id is claimed already gets the entry
	 * booked for it, or is refused if it asks for other postings, and locks and publishes nothing.
	 */
	@Override
	@Transactional
	public BookingResult book(JournalEntry entry, BookingSource source, Booker booker) {
		source.kind().checkBookedBy(booker);
		UUID id = UUID.randomUUID();
		// To the microsecond, as the database keeps it, so a repeat's answer matches the first.
		Instant bookedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
		if (!journal.claim(id, source, bookedAt)) {
			return new BookingResult.Replayed(journal.findBooked(source).answerRepeat(entry));
		}
		Map<UUID, LockedAccount> accounts = journal.lockAccounts(entry.accountIds());
		BookedEntry booked = entry.book(id, bookedAt, accounts, booker);
		journal.save(booked);
		events.publish(booked, source, accounts);
		return new BookingResult.Booked(booked);
	}

}
