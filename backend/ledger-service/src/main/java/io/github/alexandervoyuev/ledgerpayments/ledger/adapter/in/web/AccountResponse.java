package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;

record AccountResponse(UUID id, String currency, String status, long ledgerBalanceMinor,
		long availableBalanceMinor, boolean isDefault) {

	/** Without holds (Phase 2) the available balance equals the ledger balance. */
	static AccountResponse from(Account account) {
		long balanceMinor = account.balance().amountMinor();
		return new AccountResponse(account.id(), account.balance().currency().name(), code(account.status()),
				balanceMinor, balanceMinor, account.isDefault());
	}

	private static String code(AccountStatus status) {
		return switch (status) {
			case AccountStatus.Open() -> "OPEN";
		};
	}

}
