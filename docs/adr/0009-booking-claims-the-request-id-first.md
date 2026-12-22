# 9. A booking claims its caller's request id before it locks the accounts

- Status: accepted
- Date: 2026-12-22

## Context

`book-journal-entry.md` Rule 5: a booking happens at most once per caller's request id. Q9 makes it unique by the caller,
the caller's id and the kind of booking, kept with the entry for as long as it exists. A retry, also one that arrives at
the same moment as the first request, must get the first entry, never a second booking. The same id with other postings
is refused (`IDEMPOTENCY_KEY_REUSED`). A refused booking is not remembered (Q10).

`persistence-rules.md` said a booking locks its accounts first, in sorted id order, then checks and writes. The
database's last line of defence includes "the unique source id on `journal_entry`", which did not exist yet.

## Options

1. **Claim the id first.** The booking's first statement is `INSERT INTO journal_entry … ON CONFLICT (source, source_id,
   kind) DO NOTHING`, under the unique key `journal_entry_one_per_request`. A second request with the same id waits for
   the first transaction to end, then finds the id taken, having locked no account. A refusal rolls the whole
   transaction back, the claim with it, so it is not remembered.
2. **Lock the accounts, then look the id up.** Keeps the old order. Two identical requests touch the same accounts, so
   the second sees the first's entry once it gets the locks. Rejected: the same id with other postings, on other
   accounts, is not serialised by any lock. The unique key would then refuse the second request at its insert, a server
   error unless it is caught and retried.

## Decision

Option 1, chosen by the user on 2026-12-22.

- The claim inserts the entry's row with its id, the caller (the token's subject), the caller's id (the
  `Idempotency-Key` header), the kind and `booked_at`. `save` then writes only the postings and the balances.
- `source`, `source_id`, `kind` and `booked_at` are `NOT NULL`: every entry is created by a claim.

## Consequences

- A booking's order is now: claim the request id, lock the accounts in sorted id order, check, write the postings, the
  balances and, later, the outbox row, in one transaction (`persistence-rules.md`).
- No retry can book twice, whatever its postings and timing: the unique key holds even if the service misses it.
- Two claims of the same id wait for each other on the unique key, not on the accounts, and the waiting one holds no
  lock, so this adds no deadlock.
- A claim that finds its id taken answers the first entry, read back with its postings in the order they were booked
  (`posting.position`) and marked `Idempotent-Replayed: true`, or refuses other postings (`IDEMPOTENCY_KEY_REUSED`),
  and locks nothing.
- Tested: `JournalPersistenceAdapterTest.claimsACallersRequestIdOnlyOnce` (the key and the claim),
  `BookJournalEntryServiceTest.claimsTheCallersRequestIdBeforeItLocksTheAccounts` (the order),
  `BookJournalEntryServiceTest.answersARepeatedRequestWithTheEntryTheFirstRequestBooked` (the repeat) and
  `JournalPersistenceAdapterTest.readsTheEntryBookedForARequestIdBackAsItWasBooked` (the entry read back) and
  `BookJournalEntryServiceTest.refusesARepeatedRequestIdWithOtherPostings` (another body),
  `BookingControllerTest.answersARepeatedRequestWithTheFirstAnswerMarkedAsARepeat` (the header), and every row of Rule
  5 in `BookJournalEntryIT`, the retry that arrives at the same moment included.
