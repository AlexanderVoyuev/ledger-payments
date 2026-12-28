package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Rule 4 of {@code docs/specs/ledger-under-load.md}. Every run plays new random sequences of first money, money taken back,
 * transfers with a fee, and reversals. A failure names its seed: play a {@link Sequence} with it to see it again.
 */
@DisplayName("Rule 4: Must keep the books balanced after any sequence of bookings")
class LedgerPropertyTest {

	private static final int SEQUENCES = 1_000;

	private static final int STEPS = 100;

	private static final Instant BOOKED_AT = Instant.parse("2026-12-28T10:15:30Z");

	private static final UUID SETTLEMENT = new UUID(0, 1);

	private static final List<UUID> FEES = List.of(new UUID(0, 2), new UUID(0, 3));

	private static final List<UUID> CUSTOMERS = List.of(new UUID(0, 4), new UUID(0, 5), new UUID(0, 6), new UUID(0, 7));

	@Test
	@DisplayName("1,000 random sequences of 100 steps: the invariants hold after every step, and a booking is refused only when "
			+ "the payer is short")
	void keepsTheInvariantsInAnySequenceOfBookings() {
		Map<String, Integer> outcomes = new TreeMap<>();

		new Random().longs(SEQUENCES).forEach(seed -> new Sequence(seed, outcomes).play());

		// Otherwise the sequences would prove nothing about the outcome that is missing.
		assertThat(outcomes).containsOnlyKeys("first money booked", "money back booked", "money back refused",
				"transfer booked", "transfer refused", "reversal booked", "reversal refused");
	}

	@Test
	@DisplayName("The one where a customer holds 50.50 EUR and sends exactly that, fee included. It is booked, and they end at 0.00 "
			+ "EUR. With 0.01 EUR more it is refused.")
	void booksATransferOfExactlyWhatTheCustomerHolds() {
		UUID anna = CUSTOMERS.get(0);
		UUID john = CUSTOMERS.get(1);
		UUID fee = FEES.get(0);
		Ledger ledger = new Ledger();
		ledger.mustBook("first money", entry(eur(SETTLEMENT, -5050), eur(anna, 5050)), Booker.OFFICER);

		assertThatExceptionOfType(InsufficientFundsException.class)
			.isThrownBy(() -> ledger.book(entry(eur(anna, -5051), eur(john, 5001), eur(fee, 50)), Booker.SERVICE));
		assertThat(ledger.balance(anna)).isEqualTo(5050L);

		ledger.mustBook("transfer", entry(eur(anna, -5050), eur(john, 5000), eur(fee, 50)), Booker.SERVICE);
		assertThat(ledger.balance(anna)).isEqualTo(0L);
		assertThat(ledger.balance(john)).isEqualTo(5000L);
		assertThat(ledger.balance(fee)).isEqualTo(50L);
	}

	@Test
	@DisplayName("Counter-example: The one where SETTLEMENT is below zero after the first money. That is allowed "
			+ "(`book-journal-entry.md` Rule 3).")
	void letsSettlementGoBelowZero() {
		Ledger ledger = new Ledger();

		ledger.mustBook("first money", entry(eur(SETTLEMENT, -10000), eur(CUSTOMERS.get(0), 10000)), Booker.OFFICER);

		assertThat(ledger.balance(SETTLEMENT)).isEqualTo(-10000L);
		assertThat(ledger.balance(CUSTOMERS.get(0))).isEqualTo(10000L);
	}

	private static JournalEntry entry(Posting... postings) {
		return new JournalEntry(List.of(postings));
	}

	private static Posting eur(UUID accountId, long amountMinor) {
		return new Posting(accountId, new Money(amountMinor, Currency.EUR));
	}

	/** One random sequence of bookings on a new ledger. The same seed always gives the same sequence. */
	private static final class Sequence {

		private final long seed;

		private final Random random;

		private final Map<String, Integer> outcomes;

		private final Ledger ledger = new Ledger();

		private final List<BookedEntry> reversible = new ArrayList<>();

		private String where;

		Sequence(long seed, Map<String, Integer> outcomes) {
			this.seed = seed;
			this.random = new Random(seed);
			this.outcomes = outcomes;
		}

		void play() {
			for (int step = 1; step <= STEPS; step++) {
				where = "seed %dL, step %d".formatted(seed, step);
				UUID customer = oneOf(CUSTOMERS);
				switch (random.nextInt(6)) {
					case 0 -> firstMoney(customer);
					case 1 -> moneyTakenBack(customer);
					case 2 -> reversal();
					default -> transfer(customer);
				}
				ledger.checkInvariants(where);
			}
		}

		private void firstMoney(UUID customer) {
			long amount = 1 + random.nextInt(20_000);
			ledger.mustBook(where, entry(eur(SETTLEMENT, -amount), eur(customer, amount)), Booker.OFFICER);
			count("first money", true);
		}

		private void moneyTakenBack(UUID customer) {
			long amount = amountAround(ledger.balance(customer));
			BookedEntry booked = ledger.bookIfPaid(where, entry(eur(customer, -amount), eur(SETTLEMENT, amount)),
					Booker.OFFICER, ledger.balance(customer) >= amount);
			count("money back", booked != null);
		}

		private void transfer(UUID sender) {
			UUID receiver = oneOf(CUSTOMERS.stream().filter(customer -> !customer.equals(sender)).toList());
			long amount = amountAround(ledger.balance(sender) - 50);
			BookedEntry booked = ledger.bookIfPaid(where,
					entry(eur(sender, -amount - 50), eur(receiver, amount), eur(oneOf(FEES), 50)), Booker.SERVICE,
					ledger.balance(sender) >= amount + 50);
			if (booked != null) {
				reversible.add(booked);
			}
			count("transfer", booked != null);
		}

		private void reversal() {
			if (reversible.isEmpty()) {
				return;
			}
			BookedEntry original = oneOf(reversible);
			// The receiver's posting is the second one. Only the receiver can be short, never FEE.
			Posting received = original.postings().get(1).posting();
			BookedEntry booked = ledger.bookIfPaid(where, original.mirror(), Booker.SERVICE,
					ledger.balance(received.accountId()) >= received.amount().amountMinor());
			if (booked != null) {
				reversible.remove(original);
			}
			count("reversal", booked != null);
		}

		/** Half of the time within one minor unit of all the account can pay, where mistakes hide; otherwise less, or more. */
		private long amountAround(long most) {
			long amount = random.nextBoolean() ? most - 1 + random.nextInt(3) : random.nextLong(Math.max(1, most) + 100);
			return Math.max(1, amount);
		}

		private <T> T oneOf(List<T> choices) {
			return choices.get(random.nextInt(choices.size()));
		}

		private void count(String kind, boolean booked) {
			outcomes.merge(kind + (booked ? " booked" : " refused"), 1, Integer::sum);
		}

	}

	/** Stands in for the database: the balance each account was given, and the sum of its postings, kept apart. */
	private static final class Ledger {

		private final Map<UUID, LockedAccount> accounts = new HashMap<>();

		private final Map<UUID, Long> posted = new HashMap<>();

		Ledger() {
			open(SETTLEMENT, AccountKind.SETTLEMENT);
			FEES.forEach(fee -> open(fee, AccountKind.FEE));
			CUSTOMERS.forEach(customer -> open(customer, AccountKind.CUSTOMER));
		}

		private void open(UUID id, AccountKind kind) {
			accounts.put(id, new LockedAccount(new Money(0, Currency.EUR), kind));
			posted.put(id, 0L);
		}

		long balance(UUID id) {
			return accounts.get(id).balance().amountMinor();
		}

		/** The booked entry, or null when the payer is short: then, and only then, it must be refused. */
		BookedEntry bookIfPaid(String where, JournalEntry entry, Booker booker, boolean payerHasEnough) {
			if (payerHasEnough) {
				return mustBook(where, entry, booker);
			}
			assertThatExceptionOfType(InsufficientFundsException.class).as(where).isThrownBy(() -> book(entry, booker));
			return null;
		}

		BookedEntry mustBook(String where, JournalEntry entry, Booker booker) {
			BookedEntry booked;
			try {
				booked = book(entry, booker);
			}
			catch (RuntimeException ex) {
				throw new AssertionError(where + ": refused, although the payer has enough", ex);
			}
			assertThat(booked.postings().stream().map(BookedPosting::posting).toList()).as(where).isEqualTo(entry.postings());
			assertThat(booked.postings().stream().mapToLong(line -> line.posting().amount().amountMinor()).sum())
				.as("%s: the sum of the entry", where)
				.isZero();
			for (BookedPosting line : booked.postings()) {
				UUID id = line.posting().accountId();
				accounts.put(id, new LockedAccount(line.balanceAfter(), accounts.get(id).kind()));
				posted.merge(id, line.posting().amount().amountMinor(), Long::sum);
			}
			return booked;
		}

		/** Gets only the accounts it posts to, as the lock returns them. */
		private BookedEntry book(JournalEntry entry, Booker booker) {
			Map<UUID, LockedAccount> locked = new HashMap<>();
			entry.accountIds().forEach(id -> locked.put(id, accounts.get(id)));
			return entry.book(UUID.randomUUID(), BOOKED_AT, locked, booker);
		}

		void checkInvariants(String where) {
			long total = 0;
			for (UUID id : accounts.keySet()) {
				assertThat(balance(id)).as("%s: balance of %s against its postings", where, id).isEqualTo(posted.get(id));
				if (!id.equals(SETTLEMENT)) {
					assertThat(balance(id)).as("%s: balance of %s", where, id).isNotNegative();
				}
				total += balance(id);
			}
			assertThat(total).as("%s: all balances together", where).isZero();
		}

	}

}
