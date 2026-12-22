package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One booking: postings that sum to zero, so money is never created or lost (book-journal-entry.md Rule 1). */
public record JournalEntry(List<Posting> postings) {

	public JournalEntry {
		// A copy, so the postings cannot change after they were checked.
		postings = List.copyOf(postings);
		if (postings.size() < 2) {
			throw new InvalidJournalEntryException("An entry needs two or more postings");
		}
		if (!postings.stream().allMatch(Posting::movesMoney)) {
			throw new InvalidJournalEntryException("A posting must move money");
		}
		// Before the sum: an oversized posting is refused as invalid, not by an overflow while adding (Q14).
		if (!postings.stream().allMatch(Posting::movesAtMostTheCap)) {
			throw new InvalidJournalEntryException("A posting moves at most 1,000,000,000.00");
		}
		if (!onePostingPerAccount(postings)) {
			throw new InvalidJournalEntryException("One posting per account");
		}
		// Before the sum, which adds amounts without looking at their currency (Q2).
		if (!inOneCurrency(postings)) {
			throw new InvalidJournalEntryException("An entry is in one currency");
		}
		if (sumMinor(postings) != 0) {
			throw new InvalidJournalEntryException("The postings do not balance");
		}
	}

	/** The accounts this entry posts to, one per posting. */
	public List<UUID> accountIds() {
		return postings.stream().map(Posting::accountId).toList();
	}

	/**
	 * Books this entry as {@code id} at {@code bookedAt} onto its accounts, as they were read under the booking's lock, if
	 * {@code booker} may book it. Each posting gets its account's balance after it.
	 */
	public BookedEntry book(UUID id, Instant bookedAt, Map<UUID, LockedAccount> accounts, Booker booker) {
		// First: the other checks read each posting's account.
		checkAccountsExist(accounts);
		checkAccountsOpen(accounts);
		checkPermission(booker, accounts);
		checkCurrencies(accounts);
		checkFunds(accounts);
		return new BookedEntry(id, bookedAt, postings.stream()
			.map(posting -> new BookedPosting(posting, posting.balanceAfter(accounts.get(posting.accountId()).balance())))
			.toList());
	}

	private static boolean touchesSettlement(Map<UUID, LockedAccount> accounts) {
		return accounts.values().stream().anyMatch(account -> account.kind() == AccountKind.SETTLEMENT);
	}

	/**
	 * Only a bank officer books to or from SETTLEMENT, and an officer books nothing else (book-journal-entry.md Rule 7,
	 * Q12, Q13). Either refusal is "missing permission" (Q15).
	 */
	private void checkPermission(Booker booker, Map<UUID, LockedAccount> accounts) {
		switch (booker) {
			case SERVICE -> {
				if (touchesSettlement(accounts)) {
					throw new MissingPermissionException("Only a bank officer books to or from SETTLEMENT");
				}
			}
			case OFFICER -> {
				if (!isBetweenSettlementAndOneCustomer(accounts)) {
					throw new MissingPermissionException("An officer books only between SETTLEMENT and a customer account");
				}
			}
		}
	}

	/** Each posting is on an account that exists (Rule 2); the lock leaves an unknown id out. */
	private void checkAccountsExist(Map<UUID, LockedAccount> accounts) {
		for (Posting posting : postings) {
			if (!accounts.containsKey(posting.accountId())) {
				throw new UnknownAccountException(posting.accountId());
			}
		}
	}

	/**
	 * No posting touches a closed account (Rule 2, close-account.md Rule 3): it exists, so it is refused as closed, not as
	 * not found.
	 */
	private void checkAccountsOpen(Map<UUID, LockedAccount> accounts) {
		for (Posting posting : postings) {
			if (accounts.get(posting.accountId()).status() instanceof AccountStatus.Closed) {
				throw new AccountClosedException(posting.accountId());
			}
		}
	}

	/**
	 * No customer or fee account goes below zero (Rule 3). The check is on what the account is debited, fee included,
	 * against its balance as read under the lock, so two bookings at once cannot both spend the same money.
	 */
	private void checkFunds(Map<UUID, LockedAccount> accounts) {
		for (Posting posting : postings) {
			LockedAccount account = accounts.get(posting.accountId());
			if (!account.kind().mayGoBelowZero() && posting.balanceAfter(account.balance()).amountMinor() < 0) {
				throw new InsufficientFundsException(posting.accountId(), account.balance(), posting.amount());
			}
		}
	}

	/** Each posting is in its account's currency, so no money changes currency on the way (Rule 2). */
	private void checkCurrencies(Map<UUID, LockedAccount> accounts) {
		for (Posting posting : postings) {
			Currency accountCurrency = accounts.get(posting.accountId()).balance().currency();
			if (accountCurrency != posting.amount().currency()) {
				throw new CurrencyMismatchException(posting.accountId(), accountCurrency, posting.amount().currency());
			}
		}
	}

	/** Exactly two postings, one on SETTLEMENT and one on a customer account (Q16). */
	private boolean isBetweenSettlementAndOneCustomer(Map<UUID, LockedAccount> accounts) {
		List<AccountKind> kinds = accounts.values().stream().map(LockedAccount::kind).toList();
		return postings.size() == 2 && kinds.contains(AccountKind.SETTLEMENT) && kinds.contains(AccountKind.CUSTOMER);
	}

	/** Each posting then has one clear balance after it (Q3). */
	private static boolean onePostingPerAccount(List<Posting> postings) {
		return postings.stream().map(Posting::accountId).distinct().count() == postings.size();
	}

	private static boolean inOneCurrency(List<Posting> postings) {
		return postings.stream().map(posting -> posting.amount().currency()).distinct().count() == 1;
	}

	private static long sumMinor(List<Posting> postings) {
		return postings.stream().mapToLong(posting -> posting.amount().amountMinor()).reduce(0, Math::addExact);
	}

}
