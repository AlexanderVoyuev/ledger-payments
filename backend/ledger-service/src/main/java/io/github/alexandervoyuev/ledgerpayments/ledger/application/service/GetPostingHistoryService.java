package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetPostingHistoryUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.PostingHistoryRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryPage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class GetPostingHistoryService implements GetPostingHistoryUseCase {

	private final AccountRepository accounts;

	private final PostingHistoryRepository history;

	GetPostingHistoryService(AccountRepository accounts, PostingHistoryRepository history) {
		this.accounts = accounts;
		this.history = history;
	}

	/**
	 * Reads one line further than the page: only that line tells there are more postings (Rule 4, Q7). The cursor is
	 * checked after the owner, so another customer's account is not found, whatever the cursor.
	 */
	@Override
	@Transactional(readOnly = true)
	public Optional<HistoryPage> newestFirst(UUID accountId, UUID customerId, Optional<HistoryCursor> after, int size) {
		return accounts.findById(accountId)
			.filter(account -> account.isOwnedBy(customerId))
			.map(account -> {
				after.ifPresent(cursor -> cursor.checkGivenBy(accountId));
				return HistoryPage.of(accountId, history.findNewestFirst(accountId, after, size + 1), size);
			});
	}

}
