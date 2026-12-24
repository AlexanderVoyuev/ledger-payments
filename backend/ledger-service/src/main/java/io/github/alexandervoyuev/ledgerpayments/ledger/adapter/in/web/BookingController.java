package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookJournalEntryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.BookingResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Booker;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BookingSource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The booking command, on the internal network only: the gateway never routes {@code /internal/**}. The caller signs in
 * as itself with the permission to book ({@link SecurityConfiguration}).
 */
@RestController
class BookingController {

	/** The caller's own id for the booking, such as the transfer id (book-journal-entry.md Rule 5, Q20). */
	private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

	private final BookJournalEntryUseCase booking;

	BookingController(BookJournalEntryUseCase booking) {
		this.booking = booking;
	}

	@PostMapping("/internal/bookings")
	ResponseEntity<BookingResponse> book(Authentication caller,
			@RequestHeader(IDEMPOTENCY_KEY) @NotBlank @Size(max = 255) String callerId,
			@Valid @RequestBody BookingRequest request) {
		BookingResult result = booking.book(request.toEntry(),
				new BookingSource(caller.getName(), callerId, request.bookingKind()), booker(caller));
		return BookingResponse.answer(result);
	}

	/**
	 * Who books, from the token's scope. {@link SecurityConfiguration} lets in only a service with {@code ledger:book}
	 * or an officer with {@code ledger:admin}, never a sign-in with both (Q17).
	 */
	private static Booker booker(Authentication caller) {
		boolean officer = caller.getAuthorities()
			.stream()
			.anyMatch(authority -> authority.getAuthority().equals("SCOPE_ledger:admin"));
		return officer ? Booker.OFFICER : Booker.SERVICE;
	}

}
