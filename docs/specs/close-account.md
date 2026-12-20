# Close Account

Service: ledger-service
Status: agreed (2026-12-20)

## Story

As a bank customer, I want to close an account I no longer need, so that it can no longer be used.

## Constraints

- Closing moves no money, so it creates no journal entry and no postings.
- A closed account is never deleted: its journal entries and postings are append-only, so the account they point at stays forever.
- Only a booking can change a balance. Closing never empties an account; the customer empties it first.
- There are no holds in the MVP, so "zero balance" means a ledger balance of 0.00. Holds (Phase 2) will add "and no active holds".
- Ownership works as in `open-account.md` Rule 4: another customer's account is "account not found", so account ids cannot be probed.
- Out of scope, each its own story: changing the default account, listing the customer's own accounts, a bank officer closing an account
  (for example for AML, Phase 3), a bank officer settling a reversal refused by a closed account, and closing internal accounts (FEE,
  SETTLEMENT, FX, SUSPENSE).
- Open question 2 in CLAUDE.md (first money) touches this story: until bookings exist, no account can hold money, so every account a test can
  close has 0.00. The checks that need money wait for the booking story, as `open-account.md` Rule 2 did.
- This story does not settle open question 1 (uniqueness of a booking) or 3 (who calculates the fee). Q2 and Q4 below depend on them only
  through the transfer and reversal specs, which must raise them.

## Rule 1: Must close only an account with a zero balance

| Anna's EUR account holds | Outcome |
|---|---|
| 0.00 EUR | closed |
| 0.01 EUR | refused: "account not empty"; stays open with 0.01 EUR |

- Example: The one where Anna closes her account at 0.00 EUR at the same moment as a transfer of 50.00 EUR from John reaches it
  (John −50.50, Anna +50.00, FEE +0.50). Either the booking comes first, and closing is refused because Anna holds 50.00 EUR; or closing
  comes first, and the booking is refused, and nothing is booked. Never a closed account holding 50.00 EUR.
- Counter-example: The one where Anna holds 0.30 EUR, less than the 0.50 EUR fee. Under a flat fee, a transfer of everything costs
  0.80 EUR, so she could never empty the account. The transfer spec must make this possible (Q2).
- Decided: the 0.01 EUR row and the example above wait for the booking story.
- Decided (2026-12-20): "account not empty" is a business rejection, answered as 422 `ACCOUNT_NOT_EMPTY`, like
  `ACCOUNT_LIMIT_REACHED`.
- Decided (Q1): closing is final. A closed account never opens again; the customer opens a new one.
- Decided (Q2): closing never sweeps a remainder. Note for the transfer spec: a transfer that empties the sender's account must be possible,
  either with no fee or with the fee capped at the balance; that spec decides which.

## Rule 2: Must let only its owner close an account

| Who asks | Account | Outcome |
|---|---|---|
| Anna | her own | closed |
| John | Anna's | "account not found"; Anna's account stays open |
| John | does not exist | "account not found", the same answer as above |
| someone not signed in, or with an invalid token | Anna's | refused as not signed in; Anna's account stays open |
| Anna, signed in with read-only permission | her own | refused: "missing permission"; the account stays open |

- The owner is taken from the verified identity, never from the request, as in `open-account.md` Rule 3.
- Decided (Q9): closing needs the permission to change accounts, because it cannot be undone (Q1). A read-only sign-in, such as a statement
  viewer, can read the account but never close it. Opening gets the same check: see the note in `open-account.md` Rule 3.
- Decided (2026-12-20): "missing permission" is answered as 403 `MISSING_PERMISSION`.

## Rule 3: Must refuse any booking that touches a closed account

- Example: The one where John sends 50.00 EUR to Anna's closed account. It is refused as "account closed", nothing is booked, and John keeps
  his balance.
- Example: The one where a transfer of 50.00 EUR to Anna was still pending after a timeout when she closed her account at 0.00 EUR. The
  booking had not happened, so closing was allowed. When the recovery job retries it, it is refused as "account closed", and the transfer
  ends REJECTED.
- Example: The one where Anna's closed account is the sender. A booking from it is refused in the same way; a balance of 0.00 EUR
  would refuse it anyway, but the reason given is "account closed".
- Example: The one where Anna sent 50.00 EUR to John (Anna −50.50, John +50.00, FEE +0.50), emptied and closed her account, and the
  transfer is now reversed. The reversal is refused as "account closed" and nothing is booked; a bank officer settles it in a later story.
- Counter-example: The one where Anna sent all 50.50 EUR to John (Anna −50.50, John +50.00, FEE +0.50), the booking happened but its
  answer timed out, so the transfer is PENDING. Anna, now at 0.00 EUR, closes her account. When the recovery job retries with the same key,
  it gets the booking that already exists, not "account closed", and the transfer ends COMPLETED. A repeat of a booking already made is
  not a new booking (CLAUDE.md rule 7).
- Decided (Q3): the rule stays here; its acceptance tests are written in the booking story, which is the first code that books, as
  `open-account.md` Rule 2 did.
- Decided (Q4): a reversal is a booking like any other, so a closed account refuses it. No exception to test.

## Rule 4: Must still show a closed account to its owner

- Example: The one where Anna reads her closed EUR account. She sees it closed, when it was closed, a balance of 0.00 EUR, and that it is
  not her default.
- Counter-example: The one where John reads Anna's closed account. He gets "account not found", as for an open one.
- Decided (Q5): a closed account shows its closing time. An open account has none.
- Decided (2026-12-20): the closing time is `closedAt`, in ISO 8601 UTC. An open account leaves the field out, rather than sending `null`.

## Rule 5: Must close an account at most once per request key and customer

Anna first sent key K1 to close account A1, and A1 was closed.

| Next request | Outcome |
|---|---|
| Anna, K1, A1 (a retry, for example after a lost response) | first response again, marked as a repeat |
| Anna, K2, A1 | refused: "account closed" |
| Anna, K1, A2 | refused: key already used for another request; A2 stays open |
| John, K1, his own account J1 | J1 closed; keys are separate per customer |
| Anna, no key or a blank key, A2 | refused, A2 stays open |

- Example: The one where Anna's first request and its retry arrive at the same moment. A1 is closed once, and both get the same answer.
- Example: The one where Anna sends K1 and K2 for A1 at the same moment, for example from two devices. One closes A1; the other is refused
  as "account closed", not answered as a repeat.
- Example: The one where Anna opened A1 with K1, then sends K1 to close A1. It is refused: key already used for another request, and A1
  stays open.
- Example: The one where Anna closed A1 with K1, then sends K1 to open a EUR account. It is refused: key already used for another request,
  and no account is opened.
- Counter-example: The one where Anna sends K3 to close John's account and gets "account not found", then sends K3 to close her own A2. A2 is
  closed, because a refused request does not use up its key (as `open-account.md` Q6).
- Key length and the 24 hours a key is remembered work as in `open-account.md` Rule 5.
- Decided (Q6): only a retry with the same key gets the first answer. Any other request to close a closed account is refused as "account
  closed", the same answer as for a booking.
- Decided (2026-12-20): "account closed" is a business rejection, answered as 422 `ACCOUNT_CLOSED`, both here and for a booking (Rule 3).
- Decided (Q7): a key belongs to one intended action, whatever kind it is. A key used to open an account cannot close one, so a client bug
  that reuses keys shows up at once.

## Rule 6: Must not leave a closed account as the customer's default

Money sent to a customer by name or email arrives in their default account (`open-account.md` Rule 7).

| Anna's open EUR accounts before | She closes | Afterwards |
|---|---|---|
| A1 (default) | A1 | no EUR default; her next EUR account becomes the default |
| A1 (default), A2 | A2 | A1 stays the default |
| A1 (default), A2, A3 (A2 opened before A3) | A1 | A2 becomes the default, the open one opened earliest |

- Example: The one where Anna closes her only EUR account A1 at the same moment as she opens a new one, A2. If the closing comes first, A2 is
  her first open EUR account and becomes the default when it opens. If the opening comes first, A2 opens as a second account, and becomes
  the default when A1 closes. Either way A2 ends as her only EUR default, and a closed account is never one.
- Counter-example: The one where Anna closes her EUR default. Her USD default stays the same.
- Decided: "a customer's first account in a currency" in `open-account.md` Rule 7 means the first *open* one. That spec has a note.
- Decided (Q8): when the default closes, the open account in its currency opened earliest becomes the default, automatically, as the
  default is already chosen automatically (`open-account.md` Q10). Money sent by name or email always has somewhere to go while the customer
  has an open account in the currency. Account ids are random, so this needs each account's opening time.
- Decided (2026-12-20): an account stores its opening time when it opens. An account opened before that gets the time its opening request
  arrived. If that request was replaced, because the customer used its key again after 24 hours, it gets the time the change is installed.
- Decided (2026-12-20): two open accounts with the same opening time are ordered by account id, so the new default is always the same one.

## Rule 7: Must not count a closed account toward the account limit

The limit is 5 open accounts per currency (`open-account.md` Rule 6).

| Anna's open EUR accounts | Her closed EUR accounts | Request | Outcome |
|---|---|---|---|
| 4 | 1 | open EUR | opened, the fifth open one |
| 5 | 1 | open EUR | refused, no account created |
