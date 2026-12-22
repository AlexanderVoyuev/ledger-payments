package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** An entry only a broken caller sends: an invalid request, not a business rejection (book-journal-entry.md Q4). */
public class InvalidJournalEntryException extends RuntimeException {

	InvalidJournalEntryException(String message) {
		super(message);
	}

}
