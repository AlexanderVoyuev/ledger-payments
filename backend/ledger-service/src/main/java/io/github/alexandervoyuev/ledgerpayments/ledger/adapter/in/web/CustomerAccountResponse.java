package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;

/** What a service needs to know before it moves a customer's money. The owner is their permanent customer id. */
record CustomerAccountResponse(UUID id, UUID ownerId, String currency, String status, long availableBalanceMinor) {

	/** Without holds (Phase 2) the available balance equals the ledger balance. */
	static CustomerAccountResponse from(Account account) {
		return new CustomerAccountResponse(account.id(), account.ownerId(), account.balance().currency().name(),
				AccountResponse.code(account.status()), account.balance().amountMinor());
	}

}
