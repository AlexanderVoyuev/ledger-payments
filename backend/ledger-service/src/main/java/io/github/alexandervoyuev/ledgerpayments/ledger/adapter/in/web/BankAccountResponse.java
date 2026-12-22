package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;

/** What one of the bank's accounts holds. Without holds (Phase 2), the ledger balance is all there is. */
record BankAccountResponse(UUID id, String currency, long ledgerBalanceMinor) {

	static BankAccountResponse of(UUID id, Money balance) {
		return new BankAccountResponse(id, balance.currency().name(), balance.amountMinor());
	}

}
