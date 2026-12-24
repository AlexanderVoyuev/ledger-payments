package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.JournalEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Posting;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** The postings a caller asks to book as one entry (book-journal-entry.md Q1), and what kind of booking it is (Q9). */
record BookingRequest(@NotNull RequestedKind kind, @NotNull List<@NotNull @Valid PostingRequest> postings) {

	JournalEntry toEntry() {
		return new JournalEntry(postings.stream().map(PostingRequest::toPosting).toList());
	}

	BookingKind bookingKind() {
		return switch (kind) {
			case TRANSFER -> BookingKind.TRANSFER;
			case FIRST_MONEY -> BookingKind.FIRST_MONEY;
		};
	}

	/**
	 * The kinds a caller may book from its own postings. A reversal is not one: the ledger builds its postings itself
	 * (reverse-journal-entry.md Q1).
	 */
	enum RequestedKind {

		TRANSFER, FIRST_MONEY

	}

	record PostingRequest(@NotNull UUID accountId, long amountMinor, String currency) {

		Posting toPosting() {
			return new Posting(accountId, new Money(amountMinor, Currency.of(currency)));
		}

	}

}
