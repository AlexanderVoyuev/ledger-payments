# 10. An account's postings are ordered by a sequence number taken under the account's lock

- Status: accepted
- Date: 2026-12-22

## Context

`posting-history.md` Rule 1: an account's history shows every posting newest first, each with the balance after it, so
each line's balance after is the one before it plus its amount. Q1 asks what "newest first" means when two bookings on
the same account wait for each other.

A booking takes its time (`journal_entry.booked_at`) when it claims its caller's request id, before it locks the accounts
(ADR 9). So T1 can claim first and take the earlier time, then wait for Anna's lock while T2 books and commits. T1's
balance after then follows T2's, although T1's time is earlier. Ordered by `booked_at`, Anna's history would show T2 as
the newest line, and its balance after would not be the balance on her account.

Postings had no order of their own across entries: the key is `(entry_id, account_id)`, and `position` orders postings
inside one entry only.

## Options

1. **A sequence number on each posting, taken when it is inserted.** `posting.seq bigint GENERATED ALWAYS AS IDENTITY`,
   unique. A booking inserts its postings while it holds its accounts' locks, and the next booking on the same account
   gets that lock only after this one commits, so on one account the numbers rise in the order the balance changed. The
   line shows the booking's time, which under contention can be a moment out of order.
2. **Option 1, plus a second time on each posting**, taken when it changes the balance, so the times shown never go
   backwards. Rejected: a booking would have two times, apart by the wait for the lock, and the booking's answer already
   shows one (`book-journal-entry.md` Rule 4).
3. **Order by `booked_at`.** Rejected: under contention a line's balance after would not follow from the line before it,
   and the newest line would not show the account's balance.
4. **Take `booked_at` after the locks.** Rejected: the claim inserts the entry with its time before it locks (ADR 9), and
   an entry is never changed afterwards (CLAUDE.md rule 2).

## Decision

Option 1, as the spec decided (Q1, accepted by the user on 2026-12-22).

- `V202612221300__add_posting_seq.sql` adds `seq` as an identity column, generated always, so the service can never set
  it; a unique constraint, `posting_seq_unique`; and an index on `(account_id, seq)` for the history query.
- `JournalPersistenceAdapter.findNewestFirst` orders by `seq DESC`, never by `booked_at`.
- The sequence keeps PostgreSQL's default cache of 1.

## Consequences

- An account's history always follows its balances: the newest line's balance after is the balance on the account.
- The order rests on two things the code must keep. Both are now in `persistence-rules.md`:
  - **Postings are inserted while their booking holds its accounts' locks.** A posting inserted before the lock could take
    a smaller number than a posting that changed the balance before it.
  - **The sequence is never cached above 1.** With a cache, each session reserves a block of numbers, and a later posting
    in another session could take a smaller one.
- Two lines in a history can show times a moment out of order. The API documents this (`docs/api/ledger-service.yaml`).
- The history's cursor (Rule 4) names the account and the last line's entry, so `seq` stays inside the database. The adapter
  looks up that posting's `seq`, and the keyset query can use the `(account_id, seq)` index.
- Postings stored before the migration got numbers in the order the table returned them, not their booking order. None
  existed outside tests.
- No measurement: the index serves the ordered query, but no load test has been run yet (Phase 3).
- Tested: `JournalPersistenceAdapterTest.readsAnAccountsPostingsNewestFirstInTheOrderTheyChangedItsBalance` stores the
  inverted case directly: T1 has the earlier time and changes the balance after T2. `PostingHistoryIT` Rule 1 sends two
  transfers at the same moment and checks that the lines follow the balances in whichever order they were booked; it
  cannot force the inversion through the API.
