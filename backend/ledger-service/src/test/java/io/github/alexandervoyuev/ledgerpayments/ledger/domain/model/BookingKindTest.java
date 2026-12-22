package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BookingKindTest {

	/**
	 * The kind of a booking says who may book it (book-journal-entry.md Rule 7, Q21): a service books a transfer, and
	 * only a bank officer books the first money. Anything else is "missing permission".
	 */
	@ParameterizedTest(name = "{0} asks for {1}: {2}")
	@CsvSource(delimiter = '|', textBlock = """
			# booker | kind        | outcome
			SERVICE  | TRANSFER    | allowed
			OFFICER  | FIRST_MONEY | allowed
			SERVICE  | FIRST_MONEY | Only a bank officer books the first money
			OFFICER  | TRANSFER    | Only a service books a transfer
			""")
	void letsOnlyItsOwnBookerBookAKind(Booker booker, BookingKind kind, String outcome) {
		if (outcome.equals("allowed")) {
			assertThatNoException().isThrownBy(() -> kind.checkBookedBy(booker));
		}
		else {
			assertThatExceptionOfType(MissingPermissionException.class).isThrownBy(() -> kind.checkBookedBy(booker))
				.withMessage(outcome);
		}
	}

}
