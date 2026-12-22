package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PostingLineTest {

	/**
	 * A transfer's line shows the transfer id, the customer's own; a first-money line shows no caller's id, because the
	 * officer's request id is an internal key (posting-history.md Rule 2, Q4).
	 */
	@ParameterizedTest(name = "{0} booked by {1} with id {2}: {3}")
	@CsvSource(delimiter = '|', textBlock = """
			# kind      | caller            | caller's id                          | transfer id shown
			TRANSFER    | transfers-service | 7c3e9a15-2d4b-4f60-8e17-b9a0c5d2f314 | 7c3e9a15-2d4b-4f60-8e17-b9a0c5d2f314
			FIRST_MONEY | officer-1         | officer-request-42                   | none
			""")
	void showsTheTransferIdOnlyOnATransfersLine(BookingKind kind, String caller, String callerId, String shown) {
		UUID account = UUID.randomUUID();
		PostingLine line = new PostingLine(UUID.randomUUID(), Instant.parse("2026-12-22T10:15:30Z"),
				new BookingSource(caller, callerId, kind),
				new BookedPosting(new Posting(account, new Money(5000, Currency.EUR)), new Money(5000, Currency.EUR)));

		assertThat(line.transferId()).isEqualTo(shown.equals("none") ? Optional.empty() : Optional.of(shown));
	}

}
