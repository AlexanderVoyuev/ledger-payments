package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.PostingLine;

public interface PostingHistoryRepository {

	/**
	 * Every posting on the account, newest first: in the order they changed its balance, so each balance after follows
	 * from the one before it (posting-history.md Rule 1, Q1). Each with the booking that made it (Rule 2). At most
	 * {@code limit} lines, starting after the cursor's posting, if there is one (Rule 4). Refuses a cursor
	 * whose entry has no posting on the account.
	 */
	List<PostingLine> findNewestFirst(UUID accountId, Optional<HistoryCursor> after, int limit);

}
