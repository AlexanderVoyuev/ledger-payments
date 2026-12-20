package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Instant;
import java.util.Objects;

public sealed interface AccountStatus {

	record Open() implements AccountStatus {
	}

	/** Final: a closed account never opens again. {@code at} is when it closed. */
	record Closed(Instant at) implements AccountStatus {

		public Closed {
			Objects.requireNonNull(at, "A closed account must have a closing time");
		}

	}

}
