package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

public sealed interface AccountStatus {

	record Open() implements AccountStatus {
	}

}
