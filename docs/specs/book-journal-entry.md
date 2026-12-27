# Book a Journal Entry

Service: ledger-service
Status: agreed (2026-12-21)

## Story

As a service that moves money, such as `transfers-service`, I want `ledger-service` to book a journal entry of two or more postings in one
step, so that money moves all or nothing, is never booked twice, and the ledger always balances.

## Constraints

- Booking is an internal command. Customers never book directly: they send a transfer (its own story), and they see a booking only as a
  changed balance on their account.
- An entry is two or more postings that sum to zero per currency (CLAUDE.md rule 1). Entries and postings are never changed or deleted; a
  correction is a reversal, which is its own story (CLAUDE.md rule 2).
- There are no holds in the MVP, so the available balance equals the ledger balance.
- MVP bookings are same-currency (CLAUDE.md rule 4). Moving money across currencies through FX accounts is Phase 2.
- A booking that touches a closed account is refused as "account closed". That rule is `close-account.md` Rule 3, and its acceptance tests
  are written in this story, as that spec decided. So are the 0.01 EUR row and the closing race in `close-account.md` Rule 1, and the
  counter-example in `open-account.md` Rule 2 (Anna's new account starts at 0.00 EUR while another holds 100.00 EUR).
- Out of scope, each its own story: sending a transfer (the request, the fee amount, PENDING after a timeout, the recovery job), reversal,
  posting history, publishing entries to Kafka through the outbox, holds (Phase 2), FX (Phase 2), closing internal accounts.
- Open questions in CLAUDE.md: this story settles 1 (uniqueness of a booking, Q9) and 2 (first money, Q12). Its answer to Q1 leans on 3
  (who calculates the fee), which the transfer spec confirms. It does not settle 4 (key of `ledger.entries`): that waits for the outbox
  story.
- Decided (Q1, 2026-12-21): a caller books by sending a list of postings that already balance, fee included. `ledger-service` checks and
  books them, and knows nothing about fees, so the fee is calculated by `transfers-service`; the transfer spec confirms this and adds the
  fee to the transfer. Payouts, reversals and the first money in Rule 7 use the same command. Rejected: a transfer-shaped command ("move
  50.00 EUR from Anna to John"), because every new kind of booking would need a new command. Changed for reversals (2026-12-23,
  `reverse-journal-entry.md` Q1): the caller names the transfer, and `ledger-service` builds the mirrored postings itself.

## Rule 1: Must book only an entry whose postings balance

| Postings | Outcome |
|---|---|
| Anna −50.00 EUR, John +50.00 EUR | booked |
| Anna −50.50 EUR, John +50.00 EUR, FEE +0.50 EUR | booked: one entry, three postings |
| Anna −50.00 EUR, John +49.99 EUR | refused: does not balance; nothing booked |
| Anna −50.00 EUR only | refused: an entry needs two or more postings; nothing booked |
| Anna −50.00 EUR, John +50.00 EUR, Maria 0.00 EUR | refused: a posting must move money; nothing booked |
| no postings | refused; nothing booked |
| Anna −50.00 EUR, John +50.00 EUR, Maria −10.00 USD, Peter +10.00 USD | refused: one currency per entry; nothing booked |
| Anna −50.00 EUR, Anna −0.50 EUR, John +50.00 EUR, FEE +0.50 EUR | refused: one posting per account; nothing booked |
| Anna −1,000,000,000.00 EUR, John +1,000,000,000.00 EUR | booked; the largest posting |
| Anna −1,000,000,000.01 EUR, John +1,000,000,000.01 EUR | refused: a posting moves at most 1,000,000,000.00; nothing booked |

- Decided (Q2, 2026-12-21): in the MVP every posting of an entry is in one currency, even if each currency balances on its own. A
  cross-currency move (Phase 2) brings its own rule.
- Decided (Q3, 2026-12-21): one posting per account per entry; the caller adds the amounts first. Each posting then has one clear balance
  after it, and the fee is still its own posting on its own account.
- Decided (Q4, 2026-12-21): every refusal in this table is an invalid request, like a missing currency when opening an account, not a
  business rejection. Only a broken caller sends one, and nothing about it is stored.
- Decided (Q14, 2026-12-21): a posting moves at most 1,000,000,000.00 in its currency, for every caller, a bank officer's funding
  included. It is a technical cap, 1000 times the transfer limit (`send-transfer.md` Q12), that keeps every sum and balance far inside a
  `long` of minor units: a balance would need more than 92 million of the largest postings to overflow. A larger posting is an invalid
  request, like the other refusals in this table. The business limit lives in `transfers-service`, so it can change without touching the
  ledger. Rejected: a cap of 1,000,000.50 (it ties the ledger to the fee and limits funding), and no cap (an overflow would be answered
  as a server error).

## Rule 2: Must post only to an existing account, in that account's currency

| Postings | Accounts | Outcome |
|---|---|---|
| Anna −50.00 EUR, John +50.00 EUR | both EUR | booked |
| Anna −50.00 EUR, John +50.00 EUR | John's account is USD | refused: "currency mismatch"; nothing booked |
| Anna −50.00 EUR, an unknown account +50.00 EUR | the second account does not exist | refused: "account not found"; nothing booked, Anna keeps her balance |

- Counter-example: a closed account is an account that exists, but a booking that touches it is refused as "account closed"
  (`close-account.md` Rule 3), not as "account not found".
- Decided (Q18, 2026-12-21): both refusals are business rejections, answered as 422 `CURRENCY_MISMATCH` and 422 `ACCOUNT_NOT_FOUND`, like
  "account closed" (422 `ACCOUNT_CLOSED`, `close-account.md`). They depend on the stored accounts, not on the request alone. Rejected: 404
  for an unknown account, which a caller could mistake for a wrong URL or a missing route.

## Rule 3: Must never take a customer account below zero

| Account debited | Its balance | Entry | Outcome |
|---|---|---|---|
| Anna's | 50.50 EUR | Anna −50.50, John +50.00, FEE +0.50 | booked; Anna 0.00 EUR |
| Anna's | 50.49 EUR | Anna −50.50, John +50.00, FEE +0.50 | refused: "insufficient funds"; nothing booked; Anna keeps 50.49 EUR, John and FEE unchanged |
| SETTLEMENT EUR | 0.00 EUR | SETTLEMENT −100.00, Anna +100.00 | booked; SETTLEMENT −100.00 EUR |

- Example: The one where Anna holds 100.00 EUR, and two bookings arrive at the same moment: Anna −60.00, John +60.00 and Anna −50.00,
  Maria +50.00. One is booked and the other is refused as "insufficient funds". Anna ends at 40.00 or 50.00 EUR, never below zero.
- The fee is on top of the amount: Anna needs 50.50 EUR to send 50.00 EUR. The check is on what she is debited, fee included.
- CUSTOMER and FEE accounts never go below zero; SETTLEMENT, FX and SUSPENSE may (CLAUDE.md). In the MVP only a reversal debits a FEE
  account, so that case waits for the reversal story (`reverse-journal-entry.md` Rule 1: an exact mirror debits FEE but can never take it
  below zero).
- Why SETTLEMENT goes below zero: all balances together always sum to zero. SETTLEMENT is the bank's link to the outside world, so
  SETTLEMENT −100.00 EUR records the 100.00 EUR that came in from outside and backs what the bank owes Anna. It is not an overdraft.
- Decided (Q5, 2026-12-21): accounts get a kind (CUSTOMER, FEE, SETTLEMENT, FX, SUSPENSE). A migration creates one SETTLEMENT account and
  8 FEE sub-accounts per supported currency (EUR, USD), so the three-posting entry is tested in this story. 8 stays a default that the fee
  story can change. Rejected: creating internal accounts through a command, which no MVP use case needs.
- Decided (Q6, 2026-12-21): the database safeguard against a balance below zero applies to CUSTOMER and FEE accounts only, as the domain
  rule says, and is just as strict for them. This is a deliberate change to a safeguard, recorded in an ADR. Rejected: a large opening
  balance for SETTLEMENT (no postings would explain it, and all balances would no longer sum to zero), and keeping SETTLEMENT outside the
  accounts (funding would then not be an ordinary entry).

## Rule 4: Must keep every balance equal to the sum of its postings

- Example: The one where Anna holds 50.50 EUR and John 0.00 EUR, and Anna −50.50, John +50.00, FEE +0.50 is booked. Anna reads her account
  straight away and sees 0.00 EUR; John sees 50.00 EUR. Each posting records the balance after it: Anna 0.00, John 50.00, FEE 0.50.
- Example: The one where Anna and John each hold 100.00 EUR, and Anna −10.00, John +10.00 and John −20.00, Anna +20.00 arrive at the same
  moment. Both are booked, neither waits for ever, and Anna ends at 110.00 EUR, John at 90.00 EUR.
- Counter-example: The one where Anna holds 100.00 EUR in one account and opens a second EUR account. The new account shows 0.00 EUR, and
  the first keeps 100.00 EUR (`open-account.md` Rule 2).
- A booked entry is never changed. Its answer shows the entry, when it was booked, and each posting with the balance after it.
- Decided (Q7, 2026-12-21): the check "a new account has no postings", moved here from `open-account.md` Rule 2, moves on to the posting
  history story, which is next in the build order. This story stays about booking.
- Decided (Q8, 2026-12-21): this story adds a separate owner role for migrations, and with it the database safeguard that refuses any
  change to or deletion of an entry or a posting. Entries never exist without their safeguard.

## Rule 5: Must book at most once per caller's request id

Each booking carries the caller's own id for it, such as the transfer id, and the kind of booking. They are kept with the entry for as
long as the entry exists.

`transfers-service` first sent transfer T1, and entry E1 was booked: Anna −50.50, John +50.00, FEE +0.50.

| Next request | Outcome |
|---|---|
| T1, the same postings (a retry, for example after a timeout) | E1 again, marked as a repeat; nothing booked; balances unchanged |
| T1, the same postings, three days later | E1 again, marked as a repeat; a booking is remembered as long as it exists |
| T1, other postings (Anna −20.00, John +20.00) | refused: id already used for another booking; nothing booked |
| T2, the same postings as T1 | booked as a new entry E2; two transfers of the same amount are two bookings |

- Example: The one where T1 and its retry arrive at the same moment. One entry is booked, and both get E1.
- Counter-example: The one where T3 (Anna −50.50, John +50.00, FEE +0.50) is refused because Anna holds 30.00 EUR. She then receives
  30.00 EUR, and T3 is retried. It is booked, because a refused booking is not remembered.
- `close-account.md` Rule 3 has the case where the booking happened, the answer timed out, and the account was closed before the retry: the
  retry gets the existing entry, not "account closed".
- Decided (Q9, open question 1 in CLAUDE.md, 2026-12-21): a booking is unique by its caller, the caller's id and its kind (transfer,
  reversal, first money, later payout legs). The reversal of T1 reuses T1. A transfer has exactly one booking and at most one reversal,
  and the id links them without a second id. Rejected: the caller and id alone, which would block the reversal and the second payout leg.
- Decided (Q10, 2026-12-21): a refused booking is not remembered, so a retry is checked again, as for opening and closing accounts
  (`open-account.md` Q6) and as the "account closed" retry in `close-account.md` Rule 3 assumes. `transfers-service` stores the refusal on
  the transfer anyway, and only retries a transfer whose outcome it does not know.
- Decided (Q19, 2026-12-22): the same postings in another order are other postings, so T1 resent as John +50.00, Anna −50.50, FEE +0.50 is
  refused like any other body: the id is already used for another booking. `web-rules.md` refuses the same key with a different body, and
  `transfers-service` builds its postings in the same order on every retry. Rejected: any order is the same request, which answers more
  retries as repeats but makes "the same body" mean something else here than in every other command.
- Decided (Q20, 2026-12-22): the caller's id is its `Idempotency-Key` and follows the same limits as for accounts (`open-account.md` Rule
  5) and transfers: a blank id (empty or only spaces), or one longer than 255 characters, is refused as an invalid request, and nothing is
  booked; an id of 255 characters is booked.

## Rule 6: Must book only for a trusted caller

| Who asks | Outcome |
|---|---|
| `transfers-service`, on the internal network, with its own valid identity | booked |
| anyone from outside the internal network | cannot reach booking; the gateway never routes internal commands |
| a caller on the internal network with no identity, or an invalid one | refused as not signed in; nothing booked |
| a caller with a valid identity but no permission to book | refused: "missing permission"; nothing booked |
| a caller whose identity carries both the permission to book and the officer's permission | refused: "missing permission"; nothing booked |

- Example: The one where the recovery job retries T1 hours after Anna signed out. It is booked, or gets E1 again, because booking does not
  depend on Anna's sign-in.
- Decided (Q11, 2026-12-21): `transfers-service` signs in as itself, and only a service identity with the permission to book can book.
  `transfers-service` keeps checking that Anna owns the account she sends from. This is an exception to "services forward the user's
  sign-in", because the recovery job has no user. Rejected: forwarding Anna's sign-in (it may have expired before the retry), and relying
  on the internal network alone (it stays a second line).
- Decided (Q17, 2026-12-21): an identity is either a service that books or a bank officer, never both. A sign-in that carries both
  permissions is a misconfigured identity and books nothing: "missing permission" (403 `MISSING_PERMISSION`). Rejected: letting the
  officer's permission win, or the service's: either guesses who is asking.

## Rule 7: Must let a bank officer put the first money into a customer account from SETTLEMENT

| Who asks | Entry | Outcome |
|---|---|---|
| bank officer | SETTLEMENT −100.00 EUR, Anna +100.00 EUR | booked; Anna 100.00 EUR, SETTLEMENT −100.00 EUR |
| bank officer | Anna −100.00 EUR, SETTLEMENT +100.00 EUR (Anna holds 100.00 EUR) | booked; money taken back, Anna 0.00 EUR |
| bank officer | Anna −100.00 EUR, John +100.00 EUR | refused: "missing permission", an officer books only between SETTLEMENT and a customer account; nothing booked |
| bank officer | SETTLEMENT +50.00 EUR, Anna −100.00 EUR, John +50.00 EUR | refused: "missing permission"; money would move between customers; nothing booked |
| bank officer | SETTLEMENT −100.00 EUR, FEE +100.00 EUR | refused: "missing permission"; FEE is not a customer account; nothing booked |
| bank officer | SETTLEMENT −200.00 EUR, Anna +100.00 EUR, John +100.00 EUR | refused: "missing permission"; one customer per entry; nothing booked |
| a service or a customer without the officer's permission | SETTLEMENT −100.00 EUR, Anna +100.00 EUR | refused: "missing permission"; nothing booked |

- Counter-example: The one where a bank officer funds Anna's closed account. It is refused as "account closed" (`close-account.md` Rule 3).
- The officer's own request id makes a retry safe, as in Rule 5.
- Decided (Q12, open question 2 in CLAUDE.md, 2026-12-21): a bank officer books the first money from SETTLEMENT through the internal
  booking command, with the admin permission. It is reachable only from the internal network: a test, a demo script or an operator. Every
  money test and demo goes through a real booking, and nothing new is public. Rejected: a public "deposit" (a new public endpoint and its
  own story), and putting money in through the database.
- Note from `sign-in.md` (Q14, 2026-12-27): a sign-in with the officer's permission and any permission of a customer is refused here as
  "missing permission", and nothing is booked.
- Decided (Q13, 2026-12-21): a bank officer books only between SETTLEMENT and a customer account, so they can fund an account or take money
  back, but never move it between customers. Moving money between customers is a transfer, and a correction is a reversal.
- Decided (Q15, 2026-12-21): an officer's entry that is not between SETTLEMENT and a customer account is refused as "missing permission"
  (403 `MISSING_PERMISSION`), as a service's entry touching SETTLEMENT is: whether an entry is allowed depends on who books it. Rejected:
  an invalid request (400 `VALIDATION_FAILED`), which is for an entry nobody may book (Rule 1).
- Decided (Q16, 2026-12-21): "between SETTLEMENT and a customer account" means exactly two postings, one on SETTLEMENT and one on a
  customer account. Funding two customers takes two entries. Rejected: any number of customer postings beside SETTLEMENT, which would let
  an officer move money between customers inside one entry.
- Decided (Q21, 2026-12-22): the kind of a booking says who may book it. A service books a transfer (`TRANSFER`), and only a bank officer
  books the first money (`FIRST_MONEY`). A service asking for the first money, or an officer asking for a transfer, is refused as "missing
  permission" (403 `MISSING_PERMISSION`, as in Q15), before anything is claimed, so nothing is booked or remembered. A booking is unique by
  caller, id and kind (Q9), so a service that could choose any kind could book one transfer twice under two kinds; now it has one kind, and
  one booking per transfer holds whatever kind it sends. Later kinds (reversal, payout legs) say who books them in their own stories.
  Rejected: leaving the kind to the caller, which makes "one booking per transfer" depend on the caller sending the right kind.
