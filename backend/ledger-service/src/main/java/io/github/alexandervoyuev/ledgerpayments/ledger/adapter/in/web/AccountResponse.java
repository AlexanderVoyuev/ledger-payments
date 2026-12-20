package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;

/** {@code closedAt} is left out for an open account, which has no closing time. */
record AccountResponse(UUID id, String currency, String status,
		@JsonInclude(JsonInclude.Include.NON_NULL) Instant closedAt, long ledgerBalanceMinor,
		long availableBalanceMinor, boolean isDefault) {

	/** Without holds (Phase 2) the available balance equals the ledger balance. */
	static AccountResponse from(Account account) {
		long balanceMinor = account.balance().amountMinor();
		return new AccountResponse(account.id(), account.balance().currency().name(), code(account.status()),
				closedAt(account.status()), balanceMinor, balanceMinor, account.isDefault());
	}

	private static String code(AccountStatus status) {
		return switch (status) {
			case AccountStatus.Open() -> "OPEN";
			case AccountStatus.Closed _ -> "CLOSED";
		};
	}

	private static Instant closedAt(AccountStatus status) {
		return switch (status) {
			case AccountStatus.Open() -> null;
			case AccountStatus.Closed(Instant at) -> at;
		};
	}

}
