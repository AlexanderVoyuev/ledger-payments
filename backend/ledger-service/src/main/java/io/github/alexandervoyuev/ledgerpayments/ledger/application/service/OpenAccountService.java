package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Opened;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Replayed;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRequestRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.service.AccountLimit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OpenAccountService implements OpenAccountUseCase {

	private final AccountRepository accounts;

	private final AccountRequestRepository requests;

	private final Clock clock;

	OpenAccountService(AccountRepository accounts, AccountRequestRepository requests, Clock clock) {
		this.accounts = accounts;
		this.requests = requests;
		this.clock = clock;
	}

	@Override
	@Transactional
	public OpenAccountResult open(UUID ownerId, String idempotencyKey, Currency currency) {
		Instant receivedAt = clock.instant();
		return requests.find(ownerId, idempotencyKey, AccountRequest.rememberedAfter(receivedAt))
			.<OpenAccountResult>map(request -> repeatOf(request, currency))
			.orElseGet(() -> openNew(ownerId, idempotencyKey, currency, receivedAt));
	}

	/**
	 * Saves the request before its account, in the same transaction, so a retry finds both or neither. When a request
	 * with the same key saved it in the meantime, this one opens nothing and is answered as its repeat. A request over
	 * the account limit is refused, and the rollback forgets its key.
	 */
	private OpenAccountResult openNew(UUID ownerId, String idempotencyKey, Currency currency, Instant receivedAt) {
		UUID accountId = UUID.randomUUID();
		if (!requests.save(new AccountRequest(ownerId, idempotencyKey, currency, accountId, receivedAt))) {
			return repeatOf(requests.find(ownerId, idempotencyKey, AccountRequest.rememberedAfter(receivedAt))
				.orElseThrow(), currency);
		}
		long openInCurrency = accounts.lockAndCountOpen(ownerId, currency);
		AccountLimit.allowAnother(currency, openInCurrency);
		Account account = Account.open(accountId, ownerId, currency, openInCurrency, receivedAt);
		accounts.save(account);
		return new Opened(account);
	}

	/** A saved request always has its account: both are committed in one transaction. */
	private Replayed repeatOf(AccountRequest request, Currency currency) {
		return new Replayed(request.answerRepeat(currency, accounts.findById(request.accountId()).orElseThrow()));
	}

}
