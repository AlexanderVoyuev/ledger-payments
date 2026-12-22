package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryPage;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.PostingLine;

/**
 * One account's postings, newest first, each with the balance after it (posting-history.md Rule 1) and the booking that
 * made it (Rule 2). Never the entry's other postings, so no other account shows (Q3).
 * {@code nextCursor} is left out of the last page (Rule 4, Q7).
 */
record PostingHistoryResponse(List<Item> items, @JsonInclude(JsonInclude.Include.NON_NULL) String nextCursor) {

	static PostingHistoryResponse from(HistoryPage page) {
		return new PostingHistoryResponse(page.lines().stream().map(Item::from).toList(),
				page.next().map(HistoryCursorText::write).orElse(null));
	}

	/** {@code transferId} is left out of a first-money line, which shows no caller's id (Q4). */
	record Item(UUID entryId, Instant bookedAt, String kind, @JsonInclude(JsonInclude.Include.NON_NULL) String transferId,
			long amountMinor, String currency, long balanceAfterMinor) {

		static Item from(PostingLine line) {
			Money amount = line.posting().posting().amount();
			return new Item(line.entryId(), line.bookedAt(), line.source().kind().name(), line.transferId().orElse(null),
					amount.amountMinor(), amount.currency().name(), line.posting().balanceAfter().amountMinor());
		}

	}

}
