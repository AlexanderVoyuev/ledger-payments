# Posting History

Service: ledger-service
Status: agreed (2026-12-22)

## Story

As a bank customer, I want to see every posting on my account, newest first, with the balance after each one, so that I can see how my
balance came to be and check every movement of my money.

## Constraints

- Reading the history moves no money and changes nothing. It needs no request key: reading twice gives the same answer, plus anything
  booked in between.
- The history is the ledger's own record: one line per posting on the account. Entries and postings are never changed or deleted (CLAUDE.md
  rule 2), so a line, once shown, is shown the same way for ever. A correction is a reversal, which adds a line of its own and leaves the
  original one in place; the reversal story tests that.
- There are no holds in the MVP, so every line is a booked posting. Holds (Phase 2) do not appear in this history.
- Every posting is in the account's currency (`book-journal-entry.md` Rule 2), so a history never mixes currencies.
- Ownership works as in `open-account.md` Rule 4: another customer's account is "account not found", so account ids cannot be probed.
- This story picks up the check moved here from `open-account.md` Rule 2 (by `book-journal-entry.md` Q7): a new account has no postings.
- Design docs: "Modulith design" lists the history under the account, readable with the permission to read accounts, newest first, one
  page at a time with a cursor. Lists use cursor pagination, never offsets (`web-rules.md`).
- Out of scope, each its own story: the history of internal accounts (FEE, SETTLEMENT) for a bank officer (see Q5), filtering by period or
  kind (Q9), a downloadable statement (camt.053 is Phase 3), the details of a transfer (`transfers-service`), and reversals.
- Open questions in CLAUDE.md: this story touches none of them. Open question 4 (key of `ledger.entries`) is about publishing entries, not
  reading them.

## Rule 1: Must show every posting on the account, newest first, each with the balance after it

Anna opens a EUR account. A bank officer funds it (SETTLEMENT −100.00, Anna +100.00), then Anna sends 50.00 EUR to John
(Anna −50.50, John +50.00, FEE +0.50).

| Whose history | Lines, newest first | Balance shown on the account |
|---|---|---|
| Anna's new account, before the funding | none | 0.00 EUR |
| Anna's, after both bookings | −50.50 EUR, balance 49.50; +100.00 EUR, balance 100.00 | 49.50 EUR |
| John's | +50.00 EUR, balance 50.00 | 50.00 EUR |

- Example: The one where Anna reads her history straight after her transfer to John is booked. The −50.50 EUR line is already there, and
  its balance after equals the balance on her account.
- Example: The one where Anna sends all 50.50 EUR (Anna −50.50, John +50.00, FEE +0.50). Her newest line shows −50.50 EUR and a balance of
  0.00 EUR.
- Counter-example: The one where Anna, holding 49.50 EUR, tries to send another 50.00 EUR and is refused as "insufficient funds". Her
  history is unchanged: a refused booking leaves no line.
- Counter-example: The one where `transfers-service` retries Anna's transfer to John after a timeout, and gets the existing entry back
  (`book-journal-entry.md` Rule 5). Anna still sees one −50.50 EUR line, not two.
- Counter-example: The one where Anna's transfer is still PENDING in `transfers-service` after a timeout, but the booking happened. Her
  history shows the −50.50 EUR line: the history shows what the ledger booked, whatever the transfer's state.
- Counter-example: The one where Anna empties and closes her account. She still sees its whole history, ending at a balance of 0.00 EUR,
  as she still sees the account itself (`close-account.md` Rule 4).
- Each line's balance after is the one before it plus its amount, so the oldest line's balance after is its amount, and the newest line's
  balance after is the balance on the account.
- Example: The one where Anna holds 100.00 EUR, and two transfers T1 (Anna −10.00, John +10.00) and T2 (Anna −20.00, Maria +20.00) arrive
  at the same moment. T1 claims its request id first, so its time is earlier, but T2 locks Anna's account first and is booked first:
  T2 leaves 80.00 EUR and T1 70.00 EUR. Her history shows T1 (balance 70.00) above T2 (balance 80.00), though T1's time is a moment
  earlier than T2's.
- Decided (Q1, 2026-12-22): "newest first" is the order in which the postings changed the account's balance, so every balance after follows
  from the line before it. A line shows its booking's time, the one the booking's answer shows (`book-journal-entry.md` Rule 4). A booking
  takes its time when it claims its request id, before it locks the accounts (ADR 9), so under contention two lines can show times a moment
  out of order, as in the example above. Rejected: a second time on each posting, taken when it changes the balance (a booking would then
  have two times, apart by the wait for the lock), and ordering by the booking's time (a line's balance after would not follow from the
  line before it).
- Decided (Q2, 2026-12-22): a transfer is one line on the sender's account, −50.50 EUR, which names the transfer; the transfer shows its
  amount and fee. The ledger knows nothing about fees (`book-journal-entry.md` Q1), and an entry has one posting per account (Q3).
  Rejected: splitting the line into −50.00 and −0.50 EUR, which the ledger cannot tell apart.

## Rule 2: Must show what booked each posting, and never another customer's account

| Whose history | Booking | What the line shows |
|---|---|---|
| Anna's | transfer T1 (Anna −50.50, John +50.00, FEE +0.50) | −50.50 EUR, balance after, time, entry, kind "transfer", T1 |
| John's | the same transfer T1 | +50.00 EUR, balance after, time, entry, kind "transfer", T1 |
| Anna's | first money (SETTLEMENT −100.00, Anna +100.00) | +100.00 EUR, balance after, time, entry, kind "first money" |

- Counter-example: The one where Anna reads the line of T1. She does not see John's account or the FEE account, and John does not see
  Anna's: the history shows only the posting on the account read, never the other postings of the entry.
- Decided (Q3, 2026-12-22): a line shows nothing of the other side. Its kind and the transfer id let the client open the transfer, which
  knows who sent it. Rejected: the other postings of the entry, which would show John's account id to Anna, so account ids could be probed
  (`open-account.md` Q4), and the FEE sub-account to both.
- Decided (Q4, 2026-12-22): a transfer's line shows the transfer id, and a first-money line shows no caller's id. The transfer id is the
  customer's own; the officer's request id is an internal key the customer has no use for. Rejected: the caller's id for every kind, and
  no caller's id at all (`transfers-service` would need a lookup by entry, which no other story needs).
- Decided (Q10, 2026-12-22): the transfer id is shown exactly as the caller sent it. Booking takes any caller's id up to 255 characters
  (`book-journal-entry.md` Q20), so a transfer booked as "T-42" shows the transfer id "T-42". `transfers-service` sends its transfer id,
  a UUID, but the ledger does not guess what a caller's ids look like, so the contract gives the transfer id as text, not as a UUID.
  Rejected: refusing a transfer booking whose id is not a UUID, which would change the booking contract.

## Rule 3: Must show the history only to the account's owner

| Who asks | Account | Outcome |
|---|---|---|
| Anna | her own, open or closed | shown |
| Anna, signed in with read-only permission | her own | shown |
| John | Anna's | "account not found" |
| John | does not exist | "account not found", the same answer as above |
| someone not signed in, or with an invalid sign-in | Anna's | refused as not signed in |
| Anna, signed in without the permission to read accounts | her own | refused: "missing permission" |

- The owner is taken from the verified identity, never from the request, as in `open-account.md` Rule 3.
- A read-only sign-in, such as a statement viewer, can read the history (`close-account.md` Q9).
- Counter-example: The one where Anna asks for the history of a FEE or SETTLEMENT account. It has no owner, so it is "account not found",
  as for any account she does not own.
- Decided (Q5, 2026-12-22): a bank officer's history of internal accounts (FEE, SETTLEMENT) is not in this story. No MVP story needs it,
  and an officer's view of the ledger belongs with reconciliation (Phase 3); the balance of an internal account can already be read on the
  internal network. Rejected: an officer's history on the internal network now.

## Rule 4: Must page through the history without skipping or repeating a posting

Anna's account has 3 postings, P3 the newest.

| Request | Lines | Next page |
|---|---|---|
| 2 per page | P3, P2 | a cursor |
| 2 per page, from that cursor | P1 | none: the end |
| 3 per page | P3, P2, P1 | none: the end, even though the page is full |
| no page size | P3, P2, P1 | none; the default page size is 50 |
| 100 per page | P3, P2, P1 | none; 100 is the largest page |
| 0 or 101 per page | refused as an invalid request | - |
| a cursor that is not one this service gave | refused as an invalid request | - |
| a cursor that the history of Anna's other account gave | refused as an invalid request | - |

- Example: The one where Anna reads the first page (P3, P2), and John then sends her 10.00 EUR, which books P4. Her next page, from the
  cursor, is P1: nothing skipped and nothing repeated. P4 appears when she reads the first page again.
- Counter-example: The one where Anna's new account has no postings. The first page is empty, with no next page.
- Decided (Q6, 2026-12-22): 50 lines per page by default, at most 100. 50 is the convention in `web-rules.md`, and the cap keeps one page
  cheap. Rejected: 20 by default, and a largest page of 500.
- Decided (Q7, 2026-12-22): a page gives a cursor only when there are more postings, so an exactly full last page has none and the client
  never fetches an empty page to find the end. Rejected: a cursor that leads to an empty page.
- Decided (Q8, 2026-12-22): a cursor belongs to the history that gave it. One used on another account's history is refused as an invalid
  request, so a client bug shows up at once, as a reused request key does (`close-account.md` Q7). Rejected: reading it as a position in
  the other account's history.
- Decided (Q9, 2026-12-22): no filter by period or kind in this story. Paging covers the MVP screens; a statement for a period is its own
  story. Rejected: a period filter now.
