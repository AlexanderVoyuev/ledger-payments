# Reverse a Journal Entry

Service: ledger-service
Status: agreed (2026-12-23)

## Story

As the bank, I want a booked transfer to be undone by a new entry that mirrors it, so that everyone's money is put back and the ledger still
shows both what happened and how it was corrected.

## Constraints

- A reversal is a booking like any other (`close-account.md` Q4): it is all or nothing, balances, and keeps every balance equal to the sum
  of its postings (`book-journal-entry.md` Rules 1 to 4).
- It is an internal command, reachable only from the internal network, as booking is (`book-journal-entry.md` Rule 6).
- This story covers the ledger only. Out of scope, each its own story: asking for the reversal of a transfer and its state REVERSED
  (`transfers-service`), a bank officer settling a reversal that was refused (`close-account.md`), publishing entries through the outbox,
  and chargebacks or disputes.
- This story picks up tests that wait for it: the reversal example of `close-account.md` Rule 3 (Rule 4 here), a reversal that debits FEE
  from `book-journal-entry.md` Rule 3 (Rule 1 here), and the unchanged original line from `posting-history.md` (Rule 2 here).
- Open questions in CLAUDE.md: this story touches none of them. It confirms the proposed default "a reversal that would push the receiver
  below zero is rejected" (Q4).

In every rule, unless it says otherwise, Anna held 100.00 EUR, John 0.00 EUR and the FEE account 0.00 EUR. Transfer T1 was booked as entry
E1: Anna −50.50, John +50.00, FEE +0.50. Anna then holds 49.50 EUR, John 50.00 EUR and FEE 0.50 EUR.

## Rule 1: Must book a reversal as the exact mirror of the original entry

| Original entry | Reversal | Balances afterwards |
|---|---|---|
| Anna −50.50, John +50.00, FEE +0.50 | Anna +50.50, John −50.00, FEE −0.50 | Anna 100.00, John 0.00, FEE 0.00 |
| Anna −0.30, John +0.30 (Anna held 0.30 EUR, so there was no fee, `send-transfer.md` Q7) | Anna +0.30, John −0.30 | Anna 0.30, John 0.00 |

- Counter-example: The one where Anna sent a second transfer T2 with the same amounts. Reversing T1 leaves T2 as it is: Anna +50.50,
  John −50.00, FEE −0.50 is booked once, not twice.
- The fee goes back to the customer from the same fee sub-account that received it. An exact mirror can never take that account below zero,
  because it only gives back what the account received, and nothing else debits it in the MVP. So `book-journal-entry.md` Rule 3 gets its
  example of a reversal that debits FEE, but a reversal refused because FEE is short cannot happen.
- Decided (Q1, 2026-12-23): the caller names the transfer, and `ledger-service` builds the mirror from the stored entry, so a wrong mirror
  cannot be asked for. This changes `book-journal-entry.md` Q1, which said that reversals use the booking command with a list of postings;
  that spec has a note. Rejected: the caller sending the mirrored postings (it must rebuild what the ledger already knows, and the ledger
  must check them), and any balanced postings, unchecked (a "reversal" could move any amount between any customers).
- Decided (Q2, 2026-12-23): the fee is always given back. The transfer is undone as if it never happened, and the entry stays an exact mirror.
  Rejected: the bank keeping the fee (no longer a mirror, against CLAUDE.md rule 2), and letting the caller choose.
- Decided (Q3, 2026-12-23): a reversal is all or nothing. A partial refund is a new transfer from John to Anna. Rejected: partial reversals (the
  ledger must track how much is still reversible, and "at most one reversal" in `book-journal-entry.md` Q9 falls).

## Rule 2: Must never change the original entry

- Example: The one where Anna reads her history after T1 is reversed. Newest first: +50.50 EUR, balance 100.00, kind "reversal", T1; then
  −50.50 EUR, balance 49.50, kind "transfer", T1, exactly as it was shown before the reversal.
- Counter-example: The one where a reversal is refused (Rule 3). It leaves no line: Anna's and John's histories are unchanged.
- A reversal has its own entry and its own time; it is never dated back to the original.
- Decided (Q5, 2026-12-23): a reversal's line shows the kind "reversal" and the transfer id, as a transfer's line does (`posting-history.md` Q4).
  The two lines are linked by T1, and the client can open the transfer. Rejected: the kind only, because Anna could not tell which
  transfer was reversed.

## Rule 3: Must refuse a reversal that takes a customer account below zero

| John's balance when T1 is reversed | Outcome |
|---|---|
| 50.00 EUR | reversed; John 0.00 EUR |
| 49.99 EUR | refused: "insufficient funds"; nothing booked; Anna keeps 49.50 EUR, John 49.99 EUR, FEE 0.50 EUR |

- Example: The one where John holds 50.00 EUR, and the reversal of T1 and his own transfer to Maria (John −50.00, Maria +49.50, FEE +0.50)
  arrive at the same moment. One is booked and the other is refused as "insufficient funds". John ends at 0.00 EUR, never below.
- Counter-example: The one where John spent the 50.00 EUR but later received 80.00 EUR from Maria. The reversal is booked and John keeps
  30.00 EUR: what counts is his balance now, not whether it is the same money.
- Decided (Q4, 2026-12-23): when John no longer has the money, the whole reversal is refused as "insufficient funds" (422 `INSUFFICIENT_FUNDS`).
  This confirms the proposed default in CLAUDE.md. Rejected: taking what John has and booking the rest to SUSPENSE (it needs a way to
  collect the debt, and fits the later story for a bank officer), and letting John go below zero (it breaks CLAUDE.md rule 3).

## Rule 4: Must refuse a reversal that touches a closed account

| Closed before the reversal | Outcome |
|---|---|
| Anna's account (she emptied it first) | refused: "account closed"; nothing booked; John keeps 50.00 EUR |
| John's account (he emptied it first) | refused: "account closed", not "insufficient funds"; nothing booked |

- Counter-example: The one where T1 was reversed but the answer was lost, and John, now at 0.00 EUR, closed his account. The retry gets the
  existing reversal, not "account closed" (as in `close-account.md` Rule 3).
- Already decided in `close-account.md` (Q4 there), so there is no question here.

## Rule 5: Must reverse a transfer at most once

| Request | Outcome |
|---|---|
| reverse T1, the first time | booked as a new entry E2 |
| reverse T1 again (a retry, or a second request days later) | E2 again, marked as a repeat; nothing booked; balances unchanged |

- Example: The one where two requests to reverse T1 arrive at the same moment. One entry is booked, and both get E2.
- Example: The one where T1 is reversed, and the recovery job then retries the booking of T1. It gets E1 again, marked as a repeat; the
  transfer is not booked a second time.
- Counter-example: The one where the reversal of T1 is refused because John holds 49.99 EUR. He then receives 10.00 EUR, and the reversal is
  retried. It is booked, because a refused booking is not remembered (`book-journal-entry.md` Q10).
- The reversal of T1 reuses the id T1 with its own kind, so no second id is needed (`book-journal-entry.md` Q9, agreed).

## Rule 6: Must reverse only a transfer that was booked

| What is to be reversed | Outcome |
|---|---|
| T1, booked | reversed |
| T9, never booked: unknown, or refused when it was sent | refused: "nothing to reverse"; nothing booked |
| the first money a bank officer put into Anna's account (SETTLEMENT −100.00, Anna +100.00) | refused: "nothing to reverse" (Q6); nothing booked |
| E2, the reversal of T1 | refused: "nothing to reverse"; a reversal is final (Q7); nothing booked |

- Counter-example: The one where T1 was booked two years ago. It is still reversed, if John has the money (Q8).
- Example: The one where the reversal of T1 arrives while T1 is still being booked. Either T1 is booked first and then reversed, or the
  reversal is refused as "nothing to reverse" and can be retried. Never a reversal without its original.
- Decided (Q6, 2026-12-23): the first money cannot be reversed. A bank officer already takes it back with an ordinary entry, Anna −100.00,
  SETTLEMENT +100.00 (`book-journal-entry.md` Rule 7). Rejected: a second way to do the same thing.
- Decided (Q7, 2026-12-23): a reversal is final. CLAUDE.md has no state after REVERSED; if the reversal was a mistake, a new transfer is sent.
  Rejected: reversing a reversal, which would let T1 be booked, reversed and booked again.
- Decided (Q8, 2026-12-23): the ledger has no time limit. If the bank wants one, it is a business limit and belongs in `transfers-service`, as
  the transfer limit does. Rejected: a fixed limit in the ledger, for example 13 months.
- Decided (Q9, 2026-12-23): "nothing to reverse" is a business rejection, answered as 422 with a new code `ENTRY_NOT_FOUND`, so that it is not
  mistaken for a wrong URL (`book-journal-entry.md` Q18). Rejected: 422 `TRANSFER_NOT_REVERSIBLE` (the public answer of
  `transfers-service`), and 404.

## Rule 7: Must reverse only for the service that booked the transfer

| Who asks to reverse T1 | Outcome |
|---|---|
| `transfers-service`, which booked T1, with its own identity | reversed |
| another service with permission to book, which did not book T1 | refused: "nothing to reverse"; it has no T1 of its own; nothing booked |
| a bank officer, directly at the ledger | refused: "missing permission" (Q10); nothing booked |
| a customer, or a service without permission to book | refused: "missing permission"; nothing booked |
| a caller whose identity carries both the permission to book and the officer's permission | refused: "missing permission" (`book-journal-entry.md` Q17); nothing booked |
| no identity, or an invalid one | refused as not signed in; nothing booked |

- Example: The one where the recovery job retries the reversal of T1 hours after the officer who asked for it signed out. It is booked, or
  gets E2 again, because it does not depend on the officer's sign-in.
- Decided (Q10, 2026-12-23): only the service that booked the transfer reverses it, with its permission to book. A bank officer asks
  `transfers-service`, which checks the officer's permission there, so the transfer becomes REVERSED together with its money.
  `web-rules.md` said "Reversals need `ledger:admin`" without naming the service, and now does. Rejected: the officer directly at the
  ledger, alone or as well (`transfers-service` would not know, and T1 would stay COMPLETED with its money returned).
- Note from `sign-in.md` (Q14, 2026-12-27): `transfers-service` must refuse a request for a reversal, as "missing permission", from a
  sign-in with the officer's permission and any permission of a customer. Otherwise a customer who got the officer's role by mistake could
  have their own transfers reversed.
- Decided (Q11, 2026-12-23): the ledger keeps the calling service and T1, not who asked for the reversal or why. `transfers-service` keeps the
  officer and the reason on the transfer, in its own reversal story. Rejected: a required reason on the entry, text the ledger never uses.
