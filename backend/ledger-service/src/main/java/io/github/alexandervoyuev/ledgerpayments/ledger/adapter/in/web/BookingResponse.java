package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedEntry;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookedPosting;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * The booked entry: when it was booked, and every posting with its account's balance after it (book-journal-entry.md
 * Rule 4).
 */
record BookingResponse(UUID id, Instant bookedAt, List<PostingResponse> postings) {

	private static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

	/** A repeat gets the first answer again, marked as one (book-journal-entry.md Rule 5, web-rules.md). */
	static ResponseEntity<BookingResponse> answer(BookingResult result) {
		ResponseEntity.BodyBuilder created = ResponseEntity.status(HttpStatus.CREATED);
		ResponseEntity.BodyBuilder answer = switch (result) {
			case BookingResult.Booked _ -> created;
			case BookingResult.Replayed _ -> created.header(IDEMPOTENT_REPLAYED, "true");
		};
		return answer.body(from(result.entry()));
	}

	private static BookingResponse from(BookedEntry entry) {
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
