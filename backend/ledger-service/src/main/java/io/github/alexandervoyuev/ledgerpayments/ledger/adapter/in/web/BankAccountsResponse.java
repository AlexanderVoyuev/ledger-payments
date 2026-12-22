package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.List;
import java.util.UUID;

/**
 * The bank's accounts of one kind in one currency. Not paged, unlike other lists: there are at most 8 of a kind in a
 * currency (book-journal-entry.md Q5).
 */
record BankAccountsResponse(List<Item> items) {

	static BankAccountsResponse of(List<UUID> ids) {
		return new BankAccountsResponse(ids.stream().map(Item::new).toList());
	}

	record Item(UUID id) {
	}

}
