package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * One page of an account's history, newest first, and where the next page starts, if there is one (posting-history.md
 * Rule 4).
 */
public record HistoryPage(List<PostingLine> lines, Optional<HistoryCursor> next) {

	public HistoryPage {
		lines = List.copyOf(lines);
	}

	/**
	 * The page of {@code size} lines from {@code lookedAhead}, which was read one line further than the page. Only that
	 * extra line shows there are more postings, so an exactly full last page has no next page (Q7). The next page starts
	 * after this page's last line.
	 */
	public static HistoryPage of(UUID accountId, List<PostingLine> lookedAhead, int size) {
		if (lookedAhead.size() <= size) {
			return new HistoryPage(lookedAhead, Optional.empty());
		}
		List<PostingLine> lines = lookedAhead.subList(0, size);
		return new HistoryPage(lines, Optional.of(new HistoryCursor(accountId, lines.getLast().entryId())));
	}

}
