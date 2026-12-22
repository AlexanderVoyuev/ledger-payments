package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;

/**
 * The booked entry: when it was booked, and every posting with its account's balance after it (book-journal-entry.md
 * Rule 4).
 */
record BookingResponse(UUID id, Instant bookedAt, List<PostingResponse> postings) {

	static BookingResponse from(BookedEntry entry) {
		return new BookingResponse(entry.id(), entry.bookedAt(),
				entry.postings().stream().map(PostingResponse::from).toList());
	}

	record PostingResponse(UUID accountId, long amountMinor, String currency, long balanceAfterMinor) {

		static PostingResponse from(BookedPosting booked) {
			return new PostingResponse(booked.posting().accountId(), booked.posting().amount().amountMinor(),
					booked.posting().amount().currency().name(), booked.balanceAfter().amountMinor());
		}

	}

}
