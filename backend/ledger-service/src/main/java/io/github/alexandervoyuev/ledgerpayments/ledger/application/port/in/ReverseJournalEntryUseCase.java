package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

public interface ReverseJournalEntryUseCase {

	/**
	 * Books the exact mirror of the entry that the service {@code caller} booked for its transfer {@code transferId}, as a
	 * new entry under the same id (reverse-journal-entry.md Rule 1, Q1). The original entry never changes.
	 */
	BookingResult reverse(String caller, String transferId);

}
