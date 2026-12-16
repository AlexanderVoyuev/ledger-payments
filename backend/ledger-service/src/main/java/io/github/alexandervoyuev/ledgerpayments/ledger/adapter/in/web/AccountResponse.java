package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

record AccountResponse(UUID id, String currency, long ledgerBalanceMinor, long availableBalanceMinor) {

	/** Without holds (Phase 2) the available balance equals the ledger balance. */
	static AccountResponse from(Account account) {
		long balanceMinor = account.balance().amountMinor();
		return new AccountResponse(account.id(), account.balance().currency().name(), balanceMinor, balanceMinor);
	}

}
