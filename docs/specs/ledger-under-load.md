# Keep the Ledger Correct Under Load

Service: ledger-service
Status: agreed (2026-12-28)

## Story

As the bank, I want the ledger to stay exact however many bookings arrive at once and in whatever order, so that no customer loses money,
spends money they do not have, or pays twice.

## Constraints

- This story adds no new behaviour. It proves rules that are already agreed, on a scale and in orders that their own examples do not reach:
  `book-journal-entry.md` Rules 1, 3, 4 and 5, and `reverse-journal-entry.md` Rules 1 and 3.
- If a proof fails, the ledger is wrong, not the proof. The numbers here are never scaled down to make it pass.
- The scale comes from `test-rules.md`: 200 callers at once, 10 accounts, 10,000 transfers, and 20 identical requests.
- **The tests were written before this spec** (2026-12-28), against the agreed rules above: `LedgerUnderLoadIT` for Rules 1 to 3 and
  `LedgerPropertyTest` for Rule 4. The reversals of Rule 2 were added after it (Q2).
- Out of scope: many transfers at once in `transfers-service` and answers lost between the two services (both belong to
  `send-transfer.md`), and publishing events under load.
- It needs no Phase 2 or 3 work, and touches no open question in CLAUDE.md.

Rules 1 and 2 use ten customers with one EUR account each. In 10,000 transfers every customer sends 1,000 and receives 1,000, to and from
all the others. Each transfer is one entry: sender −1.50, receiver +1.00, FEE +0.50. The fees are spread evenly over the 8 fee sub-accounts.

## Rule 1: Must book every transfer that can be paid for, however many arrive at once

- Example: The one where each customer holds 1,500.00 EUR, enough for all 1,000 transfers they send, and 200 callers send the 10,000
  transfers. All are booked, none is refused, and none waits for ever. Each customer ends at 1,000.00 EUR, and each fee sub-account has
  625.00 EUR more.
- Counter-example: The one where Anna sends to John at the same moment as John sends to Anna. Neither blocks the other for ever; this
  happens all the time in the example above.
- Decided (Q1, 2026-12-28): this rule promises only that the result is right and that nothing waits for ever. Rejected: a minimum number of
  bookings per second, because it depends on the machine, and the test would fail on a slow one without any mistake in the ledger.

## Rule 2: Must never take an account below zero, however many bookings want the same money

- Example: The one where each customer holds 100.00 EUR, and 200 callers send the same 10,000 transfers. One in four is
  reversed at once if it was booked: sender +1.50, receiver −1.00, FEE −0.50. The customers hold 1,000.00 EUR together and every transfer
  costs them 0.50 EUR, which only a reversal gives back, so at most 2,000 transfers stay booked and not reversed. A transfer or a reversal
  without the money is refused as "insufficient funds". No account is below zero after any booking, and the customers' balances and the new
  fees together are still 1,000.00 EUR.
- Counter-example: The one where Anna holds 1.00 EUR, and John's transfer of 1.00 EUR to her has started but is not booked yet. Her own
  transfer of 1.00 EUR, which costs 1.50 EUR, is refused as "insufficient funds" and moves nothing: only money that is already booked
  counts.
- Decided (Q2, 2026-12-28): reversals are part of the load. A reversal takes money from the receiver, so it competes with the receiver's own
  transfers. Rejected: testing only one reversal against one transfer (`reverse-journal-entry.md` Rule 3).
- Decided (Q3, 2026-12-28): nobody closes an account during the load. `close-account.md` tests a closing against a booking at the same
  moment, and an account with money cannot be closed anyway. Rejected: emptying and closing some accounts meanwhile.

## Rule 3: Must book identical requests once, however many arrive at once

- Example: The one where Anna holds 1,010.00 EUR, enough to pay 20 times, and the same request for T1 arrives 20 times at once. One entry is
  booked: Anna −50.50, John +50.00, FEE +0.50. All 20 get that entry, 19 of them marked as a repeat. Anna ends at 959.50 EUR.
- Counter-example: The one where two transfers have the same accounts and amounts but different ids. They are two transfers, and both are
  booked, as in Rule 1.

## Rule 4: Must keep the books balanced after any sequence of bookings

A sequence is 100 random steps between SETTLEMENT, four customers and two fee sub-accounts, all starting at 0.00 EUR. 1,000 sequences are
tried. This rule is about the order of bookings; they come one after another, not at once.

| Step | Entry | Refused only when |
|---|---|---|
| first money | SETTLEMENT −x, customer +x | never |
| money taken back | customer −x, SETTLEMENT +x | the customer holds less than x |
| transfer | sender −(x + 0.50), receiver +x, FEE +0.50 | the sender holds less than x + 0.50 |
| reversal of a booked transfer | the exact mirror | the receiver holds less than x; never because of FEE |

After every step:

- all balances together are 0.00 EUR, and the postings of the entry sum to zero;
- every balance equals the sum of its account's postings;
- no customer or fee account is below zero.

- Example: The one where a customer holds 50.50 EUR and sends exactly that, fee included. It is booked, and they end at 0.00 EUR. With
  0.01 EUR more it is refused. In the sequences, about half of the amounts for transfers and money taken back are chosen at this boundary.
- Counter-example: The one where SETTLEMENT is below zero after the first money. That is allowed (`book-journal-entry.md` Rule 3).
- Decided (Q4, 2026-12-28): the sequences are new on every run, and a failure names the sequence, so that it can be played again. Every run
  looks for mistakes in new places. The price: a build can fail because of a mistake that was there before the change. Rejected: the same
  1,000 every time, because nothing new is ever tried.
- Decided (Q5, 2026-12-28): EUR only. No rule here depends on the currency, and refusing a mix of currencies is tested in
  `book-journal-entry.md` Rule 2. Rejected: both currencies side by side.
