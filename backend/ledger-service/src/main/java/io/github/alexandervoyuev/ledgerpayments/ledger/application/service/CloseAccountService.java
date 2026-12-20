package io.github.alexandervoyuev.ledgerpayments.ledger.application.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountResult.Closed;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountResult.Replayed;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.CloseAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out.AccountRequestRepository;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountRequest;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.service.DefaultAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CloseAccountService implements CloseAccountUseCase {

	private final AccountRepository accounts;

	private final AccountRequestRepository requests;

	private final Clock clock;

	CloseAccountService(AccountRepository accounts, AccountRequestRepository requests, Clock clock) {
		this.accounts = accounts;
		this.requests = requests;
		this.clock = clock;
	}

	/** A request key still remembered gets the first answer again, or is refused if it was used for another request. */
	@Override
	@Transactional
	public CloseAccountResult close(UUID id, UUID customerId, String idempotencyKey) {
		// To the microsecond, as the database keeps it, so this answer matches every later read.
		Instant receivedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
		return remembered(customerId, idempotencyKey, receivedAt)
			.<CloseAccountResult>map(request -> repeatOf(request, id))
			.orElseGet(() -> closeNew(id, customerId, idempotencyKey, receivedAt));
	}

	/**
	 * Saves the request in the same transaction as the closed account, so a retry finds both or neither. When a request
	 * with the same key saved it in the meantime, this one closes nothing and is answered as its repeat. A refused
	 * request rolls back, and the rollback forgets its key.
	 * <p>
	 * Locks the customer's open accounts in the currency before the domain checks the balance, so a booking cannot
	 * credit the account in between, and another close or open in the currency waits. When the default closes, the
	 * open account opened earliest becomes the default; the closed one is saved first, so there is never a second.
	 */
	private CloseAccountResult closeNew(UUID id, UUID customerId, String idempotencyKey, Instant receivedAt) {
		Account found = accounts.findById(id)
			.filter(account -> account.isOwnedBy(customerId))
			.orElseThrow(() -> new AccountNotFoundException(id));
		Currency currency = found.balance().currency();
		if (!requests.save(new AccountRequest(customerId, idempotencyKey, AccountRequest.Kind.CLOSE, currency, id,
				receivedAt))) {
			return repeatOf(remembered(customerId, idempotencyKey, receivedAt).orElseThrow(), id);
		}
		List<Account> open = accounts.lockOpenInCurrency(customerId, currency);
		// Not among them only if it closed meanwhile. findById reads the row again, and closing is final, so this read
		// cannot be out of date.
		Account account = open.stream()
			.filter(candidate -> candidate.id().equals(id))
			.findFirst()
			.orElseGet(() -> accounts.findById(id).orElseThrow());
		Account closed = account.close(receivedAt);
		accounts.save(closed);
		if (account.isDefault()) {
			DefaultAccount.successor(open.stream().filter(candidate -> !candidate.id().equals(id)).toList())
				.ifPresent(next -> accounts.save(next.becomeDefault()));
		}
		return new Closed(closed);
	}

	private Optional<AccountRequest> remembered(UUID customerId, String idempotencyKey, Instant receivedAt) {
		return requests.find(customerId, idempotencyKey, AccountRequest.rememberedAfter(receivedAt));
	}

	/** A saved request always has its account: both are committed in one transaction. */
	private Replayed repeatOf(AccountRequest request, UUID requested) {
		return new Replayed(request.answerCloseRepeat(requested, accounts.findById(request.accountId()).orElseThrow()));
	}

}
