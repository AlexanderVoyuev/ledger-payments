package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.ReverseJournalEntryUseCase;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The reversal command, on the internal network only: the gateway never routes {@code /internal/**}. The service that
 * booked a transfer names it, and the ledger builds the mirror itself (reverse-journal-entry.md Q1, Q10).
 */
@RestController
class ReversalController {

	private final ReverseJournalEntryUseCase reversal;

	ReversalController(ReverseJournalEntryUseCase reversal) {
		this.reversal = reversal;
	}

	/** No body: the transfer's id is the Idempotency-Key, which the reversal reuses (book-journal-entry.md Q9). */
	@PostMapping("/internal/reversals")
	ResponseEntity<BookingResponse> reverse(Authentication caller,
			@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String transferId) {
		return BookingResponse.answer(reversal.reverse(caller.getName(), transferId));
	}

}
