package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class JournalEntryTest {

	private static final Instant BOOKED_AT = Instant.parse("2026-12-22T10:15:30Z");

	private static final UUID ANNA = UUID.fromString("00000000-0000-0000-0000-00000000000a");

	private static final UUID JOHN = UUID.fromString("00000000-0000-0000-0000-00000000000b");

	private static final UUID MARIA = UUID.fromString("00000000-0000-0000-0000-00000000000c");

	private static final UUID SETTLEMENT = UUID.fromString("00000000-0000-0000-0000-00000000005e");

	private static final UUID FEE = UUID.fromString("00000000-0000-0000-0000-0000000000fe");

	@Test
	void recordsEachAccountsBalanceAfterItsPosting() {
		UUID entryId = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
		JournalEntry entry = new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000)));

		BookedEntry booked = entry.book(entryId, BOOKED_AT,
				Map.of(ANNA, new LockedAccount(new Money(5050, Currency.EUR), AccountKind.CUSTOMER), JOHN,
						new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER)),
				Booker.SERVICE);

		assertThat(booked).isEqualTo(new BookedEntry(entryId, BOOKED_AT,
				List.of(new BookedPosting(eur(ANNA, -5000), new Money(50, Currency.EUR)),
						new BookedPosting(eur(JOHN, 5000), new Money(5000, Currency.EUR)))));
	}

	/**
	 * A bank officer puts the first money into a customer account from SETTLEMENT, which goes below zero
	 * (book-journal-entry.md Rule 7, Q12).
	 */
	@Test
	void letsAnOfficerFundACustomerAccountFromSettlement() {
		UUID entryId = UUID.fromString("00000000-0000-0000-0000-0000000000e2");
		JournalEntry entry = new JournalEntry(List.of(eur(SETTLEMENT, -10000), eur(ANNA, 10000)));

		BookedEntry booked = entry.book(entryId, BOOKED_AT,
				Map.of(SETTLEMENT, new LockedAccount(new Money(0, Currency.EUR), AccountKind.SETTLEMENT), ANNA,
						new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER)),
				Booker.OFFICER);

		assertThat(booked).isEqualTo(new BookedEntry(entryId, BOOKED_AT,
				List.of(new BookedPosting(eur(SETTLEMENT, -10000), new Money(-10000, Currency.EUR)),
						new BookedPosting(eur(ANNA, 10000), new Money(10000, Currency.EUR)))));
	}

	/**
	 * An officer funds an account or takes money back, but never moves it between customers: that is a transfer
	 * (book-journal-entry.md Rule 7, Q13, Q15).
	 */
	@Test
	void refusesAnOfficerAnEntryBetweenTwoCustomers() {
		JournalEntry entry = new JournalEntry(List.of(eur(ANNA, -10000), eur(JOHN, 10000)));
		Map<UUID, LockedAccount> accounts = Map.of(ANNA,
				new LockedAccount(new Money(10000, Currency.EUR), AccountKind.CUSTOMER), JOHN,
				new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER));

		assertThatExceptionOfType(MissingPermissionException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e3"), BOOKED_AT, accounts, Booker.OFFICER))
			.withMessage("An officer books only between SETTLEMENT and a customer account");
	}

	/**
	 * Touching SETTLEMENT is not enough: here 50.00 still moves from Anna to John. An officer's entry is exactly one
	 * posting on SETTLEMENT and one on a customer account (book-journal-entry.md Rule 7, Q16).
	 */
	@Test
	void refusesAnOfficerAnEntryThatMovesMoneyBetweenCustomersThroughSettlement() {
		JournalEntry entry = new JournalEntry(List.of(eur(SETTLEMENT, 5000), eur(ANNA, -10000), eur(JOHN, 5000)));
		Map<UUID, LockedAccount> accounts = Map.of(SETTLEMENT,
				new LockedAccount(new Money(0, Currency.EUR), AccountKind.SETTLEMENT), ANNA,
				new LockedAccount(new Money(10000, Currency.EUR), AccountKind.CUSTOMER), JOHN,
				new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER));

		assertThatExceptionOfType(MissingPermissionException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e4"), BOOKED_AT, accounts, Booker.OFFICER))
			.withMessage("An officer books only between SETTLEMENT and a customer account");
	}

	/** FEE is the bank's own account, not a customer's: an officer funds customers only (Rule 7, Q16). */
	@Test
	void refusesAnOfficerAnEntryBetweenSettlementAndFee() {
		JournalEntry entry = new JournalEntry(List.of(eur(SETTLEMENT, -10000), eur(FEE, 10000)));
		Map<UUID, LockedAccount> accounts = Map.of(SETTLEMENT,
				new LockedAccount(new Money(0, Currency.EUR), AccountKind.SETTLEMENT), FEE,
				new LockedAccount(new Money(0, Currency.EUR), AccountKind.FEE));

		assertThatExceptionOfType(MissingPermissionException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e5"), BOOKED_AT, accounts, Booker.OFFICER))
			.withMessage("An officer books only between SETTLEMENT and a customer account");
	}

	/**
	 * A posting is in its account's currency. Booked into a USD account, 50.00 EUR would become 50.00 USD from nothing
	 * (book-journal-entry.md Rule 2).
	 */
	@Test
	void refusesAPostingInAnotherCurrencyThanItsAccount() {
		JournalEntry entry = new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000)));
		Map<UUID, LockedAccount> accounts = Map.of(ANNA,
				new LockedAccount(new Money(5000, Currency.EUR), AccountKind.CUSTOMER), JOHN,
				new LockedAccount(new Money(0, Currency.USD), AccountKind.CUSTOMER));

		assertThatExceptionOfType(CurrencyMismatchException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e6"), BOOKED_AT, accounts, Booker.SERVICE))
			.withMessage("Account 00000000-0000-0000-0000-00000000000b is in USD, not EUR");
	}

	/**
	 * Every posting needs an account that exists: the lock found none for this id, so nothing is booked
	 * (book-journal-entry.md Rule 2).
	 */
	@Test
	void refusesAPostingToAnAccountThatDoesNotExist() {
		UUID unknown = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
		JournalEntry entry = new JournalEntry(List.of(eur(ANNA, -5000), eur(unknown, 5000)));
		Map<UUID, LockedAccount> accounts = Map.of(ANNA,
				new LockedAccount(new Money(5000, Currency.EUR), AccountKind.CUSTOMER));

		assertThatExceptionOfType(UnknownAccountException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e7"), BOOKED_AT, accounts, Booker.SERVICE))
			.withMessage("Account 00000000-0000-0000-0000-0000000000ff was not found");
	}

	/**
	 * A closed account exists, but no booking may touch it: "account closed", not "account not found"
	 * (book-journal-entry.md Rule 2, close-account.md Rule 3).
	 */
	@Test
	void refusesAPostingToAClosedAccount() {
		JournalEntry entry = new JournalEntry(List.of(eur(ANNA, -5000), eur(JOHN, 5000)));
		Map<UUID, LockedAccount> accounts = Map.of(ANNA,
				new LockedAccount(new Money(5000, Currency.EUR), AccountKind.CUSTOMER), JOHN,
				new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER,
						new AccountStatus.Closed(Instant.parse("2026-12-20T10:00:00Z"))));

		assertThatExceptionOfType(AccountClosedException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e8"), BOOKED_AT, accounts, Booker.SERVICE))
			.withMessage("Account 00000000-0000-0000-0000-00000000000b is closed");
	}

	/**
	 * A customer account never goes below zero, and the fee is on top of the amount: Anna needs 50.50 EUR to send
	 * 50.00 EUR, so 50.49 EUR is one minor unit short (book-journal-entry.md Rule 3).
	 */
	@Test
	void refusesAnEntryThatWouldTakeACustomerAccountBelowZero() {
		JournalEntry entry = new JournalEntry(List.of(eur(ANNA, -5050), eur(JOHN, 5000), eur(FEE, 50)));
		Map<UUID, LockedAccount> accounts = Map.of(
				ANNA, new LockedAccount(new Money(5049, Currency.EUR), AccountKind.CUSTOMER),
				JOHN, new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER),
				FEE, new LockedAccount(new Money(0, Currency.EUR), AccountKind.FEE));

		assertThatExceptionOfType(InsufficientFundsException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000e9"), BOOKED_AT, accounts, Booker.SERVICE))
			.withMessage("Account 00000000-0000-0000-0000-00000000000a holds 5049 EUR, less than the 5050 it is debited");
	}

	/**
	 * A FEE account never goes below zero either, like a customer's: only SETTLEMENT, FX and SUSPENSE may
	 * (book-journal-entry.md Rule 3).
	 */
	@Test
	void refusesAnEntryThatWouldTakeAFeeAccountBelowZero() {
		JournalEntry entry = new JournalEntry(List.of(eur(FEE, -50), eur(JOHN, 50)));
		Map<UUID, LockedAccount> accounts = Map.of(
				FEE, new LockedAccount(new Money(49, Currency.EUR), AccountKind.FEE),
				JOHN, new LockedAccount(new Money(0, Currency.EUR), AccountKind.CUSTOMER));

		assertThatExceptionOfType(InsufficientFundsException.class)
			.isThrownBy(() -> entry.book(UUID.fromString("00000000-0000-0000-0000-0000000000ea"), BOOKED_AT, accounts, Booker.SERVICE))
			.withMessage("Account 00000000-0000-0000-0000-0000000000fe holds 49 EUR, less than the 50 it is debited");
	}

	@Test
	void refusesPostingsThatDoNotBalance() {
		List<Posting> postings = List.of(eur(ANNA, -5000), eur(JOHN, 4999));

		assertThatExceptionOfType(InvalidJournalEntryException.class).isThrownBy(() -> new JournalEntry(postings))
			.withMessage("The postings do not balance");
	}

	@Test
	void refusesASinglePosting() {
		List<Posting> postings = List.of(eur(ANNA, -5000));

		assertThatExceptionOfType(InvalidJournalEntryException.class).isThrownBy(() -> new JournalEntry(postings))
			.withMessage("An entry needs two or more postings");
	}

	@Test
	void refusesAPostingThatMovesNoMoney() {
		List<Posting> postings = List.of(eur(ANNA, -5000), eur(JOHN, 5000), eur(MARIA, 0));

		assertThatExceptionOfType(InvalidJournalEntryException.class).isThrownBy(() -> new JournalEntry(postings))
			.withMessage("A posting must move money");
	}

	@Test
	void refusesAPostingAboveTheCap() {
		List<Posting> postings = List.of(eur(ANNA, -100_000_000_001L), eur(JOHN, 100_000_000_001L));

		assertThatExceptionOfType(InvalidJournalEntryException.class).isThrownBy(() -> new JournalEntry(postings))
			.withMessage("A posting moves at most 1,000,000,000.00");
	}

	@Test
	void refusesPostingsInTwoCurrenciesEvenWhenTheAmountsCancel() {
		List<Posting> postings = List.of(eur(ANNA, -5000), usd(JOHN, 5000));

		assertThatExceptionOfType(InvalidJournalEntryException.class).isThrownBy(() -> new JournalEntry(postings))
			.withMessage("An entry is in one currency");
	}

	@Test
	void refusesTwoPostingsOnOneAccountEvenWhenTheyCancel() {
		List<Posting> postings = List.of(eur(ANNA, -5000), eur(ANNA, 5000));

		assertThatExceptionOfType(InvalidJournalEntryException.class).isThrownBy(() -> new JournalEntry(postings))
			.withMessage("One posting per account");
	}

	private static Posting eur(UUID accountId, long amountMinor) {
		return new Posting(accountId, new Money(amountMinor, Currency.EUR));
	}

	private static Posting usd(UUID accountId, long amountMinor) {
		return new Posting(accountId, new Money(amountMinor, Currency.USD));
	}

}
