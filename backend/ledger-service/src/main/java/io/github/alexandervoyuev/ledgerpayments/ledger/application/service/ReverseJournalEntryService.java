package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.ReverseJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.JournalRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ReverseJournalEntryService implements ReverseJournalEntryUseCase {

	private final JournalRepository journal;

	private final BookJournalEntryUseCase booking;

	ReverseJournalEntryService(JournalRepository journal, BookJournalEntryUseCase booking) {
		this.journal = journal;
		this.booking = booking;
	}

	/**
	 * A reversal is a booking like any other (close-account.md Q4), so the booking use case claims its id, locks, checks
	 * and saves it, in this transaction. The original is read without a lock: an entry never changes once it is booked.
	 */
	@Override
	@Transactional
	public BookingResult reverse(String caller, String transferId) {
		BookedEntry original = journal.findBooked(new BookingSource(caller, transferId, BookingKind.TRANSFER));
		return booking.book(original.mirror(), new BookingSource(caller, transferId, BookingKind.REVERSAL), Booker.SERVICE);
	}

}
