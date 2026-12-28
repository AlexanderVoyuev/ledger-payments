# Send a Transfer

Service: transfers-service
Status: agreed (2026-12-21)

## Story

As a bank customer, I want to send money from my account to another customer's account in the same currency, so that the receiver gets it
at once and I know whether it went through.

## Constraints

- A transfer is the customer's request. Its money moves as one booking in `ledger-service` (`book-journal-entry.md`): the sender pays the
  amount plus the fee, the receiver gets the amount, a fee sub-account gets the fee. `transfers-service` never moves money itself.
- States (CLAUDE.md): REQUESTED → COMPLETED, REJECTED or PENDING; PENDING → COMPLETED or REJECTED; COMPLETED → REVERSED. REVERSED belongs
  to the reversal story.
- MVP transfers are same-currency (CLAUDE.md rule 4). There are no holds, so the available balance is the ledger balance.
- The receiver is named by account id. Sending to a customer by name or email, to their default account, is its own story
  (`open-account.md` Rule 7).
- Out of scope, each its own story: reversal, publishing transfer events, listing a customer's transfers, transfers between currencies
  (Phase 2), payouts to other banks (Phase 2), limits per day and AML checks (Phase 3), and contract tests (open question 5 in CLAUDE.md).
- Notes from earlier specs that this story must settle: the fee for USD (`open-account.md` Rule 1, Q6 here), and a way to empty an
  account that holds less than the fee (`close-account.md` Rule 1, Q7 here).
- Open questions in CLAUDE.md: this story settles 3 (who calculates the fee, Q5). It does not touch 4 (key of `ledger.entries`) or 5.
- Decided (Q1, 2026-12-21): `transfers-service` asks `ledger-service` to book and waits for the answer, as CLAUDE.md and
  `book-journal-entry.md` say. Anna usually learns at once that the transfer is COMPLETED or REJECTED; only when the answer does not come
  in time is it PENDING, and the recovery job finishes it. ADR 7 describes this flow and keeps the CLAUDE.md states. Rejected: accepting
  every transfer as PENDING and booking it through messages, which hides the outcome from the first answer, changes the agreed booking
  spec and lets `ledger-service` consume messages.

## Rule 1: Must send only from the sender's own open account

| Who asks | From | Outcome |
|---|---|---|
| Anna | her own open EUR account | sent |
| Anna | John's account | "account not found"; no transfer |
| Anna | an account that does not exist | "account not found", the same answer as above; no transfer |
| Anna | her own closed account | REJECTED: "account closed"; nothing booked |
| someone not signed in, or with an invalid token | Anna's account | refused as not signed in; no transfer |
| Anna, signed in with read-only permission | her own account | refused: "missing permission"; no transfer |

- The sender is taken from the verified identity, never from the request, as in `open-account.md` Rule 3.
- Decided (Q2, 2026-12-21): only business rejections that `ledger-service` decides or confirms (insufficient funds, account closed,
  currency mismatch) become a REJECTED transfer Anna can look up. Invalid requests, "not signed in", "missing permission" and "account not
  found" create no transfer, as for opening accounts. "Account not found" for the sender means it is not Anna's, and keeping a transfer
  from someone else's account would leak that it was tried.

## Rule 2: Must send only to an open customer account in the same currency

| From | To | Outcome |
|---|---|---|
| Anna's EUR account | John's open EUR account | COMPLETED |
| Anna's EUR account | John's USD account | REJECTED: "currency mismatch"; nothing booked |
| Anna's EUR account | John's closed EUR account | REJECTED: "account closed"; nothing booked |
| Anna's EUR account | an account that does not exist | "account not found"; no transfer |
| Anna's EUR account | a bank account, such as a fee or settlement account | "account not found", the same answer as above |
| Anna's EUR account A1 | the same account A1 | refused: sender and receiver are the same account; no transfer |

- Counter-example: The one where John closes his account after Anna's transfer was checked but before it is booked. It is refused as
  "account closed" when it is booked, and nothing is booked (`close-account.md` Rule 3).
- Decided (Q3, 2026-12-21): Anna can send between two different accounts of her own in the same currency, with the same fee as any
  transfer. One fee rule is simpler than two; a free move between own accounts can be its own story.
- Decided (Q4, 2026-12-21): a closed receiver is "account closed", an unknown one "account not found". Anna then knows to ask John for
  another account. Account ids are random, so this cannot be used to search for accounts, and it shows neither owner nor balance.

## Rule 3: Must send an amount greater than zero, and debit at most 1,000,000.00 with the fee

| Amount | Outcome |
|---|---|
| 50.00 EUR | sent |
| 0.01 EUR | sent; the smallest amount |
| 0.00 EUR | refused; no transfer |
| −50.00 EUR | refused; no transfer |
| 999,999.50 EUR | sent; the largest amount: Anna is debited 1,000,000.00 EUR with the fee |
| 999,999.51 EUR | refused: the debit with the fee is above 1,000,000.00 EUR; no transfer |
| 999,999.51 USD from a USD account | refused; the same limit in USD; no transfer |
| no amount, or no currency | refused; no transfer |
| 50.00 USD from a EUR account | REJECTED: "currency mismatch"; nothing booked |

- Decided (Q12, 2026-12-21): a transfer debits at most 1,000,000.00 in its currency, fee included, so the largest amount Anna can send
  is 999,999.50. What leaves her account is what is limited. A larger transfer is an invalid request, like 0.00 EUR: refused, nothing
  stored, and the key is not used up. `ledger-service` has its own, wider cap on every posting (`book-journal-entry.md` Q14). Limits per
  day stay in Phase 3. Rejected: limiting the amount alone with the fee on top, and storing a REJECTED transfer (it would need a new
  rejection reason and error code).

## Rule 4: Must charge a flat fee on top of the amount

The fee is 0.50 EUR, set by the bank, never by the customer. It is booked in the same entry as the transfer, to one of the fee
sub-accounts, chosen from the transfer.

| Anna's EUR balance | She sends | Outcome | Booking |
|---|---|---|---|
| 50.50 EUR | 50.00 EUR | COMPLETED, fee 0.50 EUR; Anna 0.00 EUR | Anna −50.50, John +50.00, FEE +0.50 |
| 50.49 EUR | 50.00 EUR | REJECTED: "insufficient funds"; Anna keeps 50.49 EUR | none |
| 50.00 EUR | 50.00 EUR | REJECTED: "insufficient funds"; the fee is on top | none |

- Example: The one where Anna holds 100.00 EUR and sends two transfers of 50.00 EUR at the same moment, with different keys. One is
  COMPLETED and the other REJECTED as "insufficient funds": the two need 101.00 EUR. Anna ends at 49.50 EUR.
- The answer shows the amount, the fee and the state, so Anna sees what she paid.
- Decided (Q5, open question 3 in CLAUDE.md, 2026-12-21): `transfers-service` calculates the fee. It keeps the fee on the transfer and
  sends it as its own posting in the booking, as `book-journal-entry.md` Q1 expects.
- Decided (Q6, 2026-12-21): the fee for a USD transfer is 0.50 USD. One rule for both currencies, and USD accounts can already be
  opened.
- Counter-example: The one where Anna holds 0.30 EUR, less than the fee, and sends all of it: Anna −0.30, John +0.30, no fee. She ends at
  0.00 EUR and can close her account (`close-account.md` Rule 1, Q2). Had she sent 0.20 EUR, the fee would apply, and the transfer would be
  REJECTED as "insufficient funds".
- Decided (Q7, 2026-12-21): no fee when the balance is below the fee and the transfer sends all of it. With 0.50 EUR or more, Anna can
  always empty the account by sending the balance minus the fee. It costs the bank at most 0.49 EUR per account. Rejected: no fee on any
  transfer of the whole balance, and lowering the fee to what is left, because anyone could then avoid the fee.

## Rule 5: Must create at most one transfer per request key and customer

The request key works as for accounts (`open-account.md` Rule 5): a key of the client's choosing, remembered for 24 hours, at most 255
characters, kept per customer.

Anna first sent key K1 to send 50.00 EUR from A1 to John's J1, and transfer T1 was COMPLETED.

| Next request | Outcome |
|---|---|
| Anna, K1, the same transfer (a retry after a lost response) | the first answer again, marked as a repeat; still only T1, booked once |
| Anna, K1, 20.00 EUR to J1 | refused: key already used for another request; no transfer |
| Anna, K2, the same transfer | a second transfer T2; two transfers of 50.00 EUR are two transfers |
| John, K1, a transfer from his account | a transfer for John; keys are separate per customer |
| Anna, no key or a blank key | refused; no transfer |
| Anna, K1, the same transfer, 24 hours later | a new transfer; the key is forgotten |

- Example: The one where Anna's request and its retry arrive at the same moment. One transfer is created and booked once, and both get
  the same answer.
- Counter-example: The one where Anna's first request with K3 is invalid (amount 0.00 EUR). She sends K3 again with 50.00 EUR, and the
  transfer is created, because an invalid request does not use up its key (as `open-account.md` Q6).
- Decided (Q8, 2026-12-21): a REJECTED transfer uses up its key. It is a transfer that exists, and its key returns it; to try again,
  Anna sends a new request with a new key. An app that retries after a lost answer must see the same outcome, not a transfer that was
  refused and then went through. This differs from accounts because a refused transfer is kept and a refused account is not.

## Rule 6: Must not treat a late answer from the ledger as a failure

The booking may have happened even when its answer does not arrive in time.

| What happens to the booking | Anna's first answer | What happens next | Final state |
|---|---|---|---|
| booked, answer in time | COMPLETED | nothing | COMPLETED |
| refused for lack of funds, answer in time | REJECTED: "insufficient funds" | nothing | REJECTED |
| booked, answer too late | PENDING | the recovery job asks again with the same transfer; the ledger returns the booking it already made | COMPLETED, booked once |
| not booked, answer too late | PENDING | the recovery job asks again; the ledger books it | COMPLETED |
| not booked, the ledger is down | PENDING | the recovery job asks again once the ledger is back | COMPLETED or REJECTED |

- Example: The one where Anna's transfer is PENDING, and before the recovery job retries it she sends all her money elsewhere. The retry
  is refused as "insufficient funds", and the transfer ends REJECTED with nothing booked.
- Example: The one where the recovery job and Anna's own retry with K1 run at the same moment for a PENDING transfer. It is booked once.
- Counter-example: The one where John closes his account while Anna's transfer to him is PENDING and was not booked. The retry is refused
  as "account closed" and the transfer ends REJECTED (`close-account.md` Rule 3).
- Decided (Q9, 2026-12-21): a retry with the same key gets the transfer's current state, marked as a repeat: COMPLETED once the
  recovery job has finished a transfer first answered as PENDING. The first answer was "we don't know yet", so returning it again would
  hide an outcome the bank already knows. This is an exception to "a repeat returns the first answer", noted in `web-rules.md`.
- Decided (Q10, 2026-12-21): the recovery job keeps trying until the ledger answers, with growing pauses. After one hour without an
  answer, a bank officer is alerted; the transfer stays PENDING. It is never REJECTED without the ledger's answer, because the money may
  have moved.

## Rule 7: Must show a transfer only to its sender

| Who asks | Transfer | Outcome |
|---|---|---|
| Anna | T1, which she sent | shown: from, to, amount, fee, state, when it was created |
| John, the receiver | T1 | "transfer not found" |
| John | a transfer that does not exist | "transfer not found", the same answer as above |

- Example: The one where Anna's transfer was PENDING and the recovery job has completed it. Anna looks it up and sees COMPLETED.
- Decided (Q11, 2026-12-21): the receiver cannot see the transfer. John sees the money on his account; a list of incoming money comes
  with the posting history and the transfers list. It keeps the rule the same as for accounts.
- Changed (2026-12-28, `reverse-transfer.md` Q1): a bank officer may look up any single transfer by its id, with the officer's permission.
  Its test belongs to that story. Among customers, the rule stays as it is.
