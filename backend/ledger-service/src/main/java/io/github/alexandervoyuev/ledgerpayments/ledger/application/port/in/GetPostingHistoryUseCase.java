package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryPage;

public interface GetPostingHistoryUseCase {

	/**
	 * Every posting on the customer's account, newest first, each with the balance after it (posting-history.md Rule 1)
	 * and the booking that made it (Rule 2): one page of {@code size} lines, after the cursor if there is one (Rule 4).
	 * Empty when there is no such account, or it belongs to another customer: the two look the same. Refuses a cursor that
	 * another account's history gave (Q8).
	 */
	Optional<HistoryPage> newestFirst(UUID accountId, UUID customerId, Optional<HistoryCursor> after, int size);

}
