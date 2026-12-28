# Reverse a Transfer

Service: transfers-service
Status: agreed (2026-12-28)

## Story

As a bank officer, I want to reverse a completed transfer, so that the sender gets the amount and the fee back, the receiver gives the
amount back, and the transfer shows that it was reversed.

## Constraints

- `ledger-service` moves the money and decides whether it can be moved (`reverse-journal-entry.md`, implemented). This story covers the
  request, the state of the transfer, and the record of who asked and why. `transfers-service` never moves money itself.
- Already decided, so not asked again here:
  - A bank officer asks `transfers-service`, which reverses the booking with its own identity (`reverse-journal-entry.md` Q10).
  - The fee is always given back (its Q2), a reversal is all or nothing (its Q3), and a reversal is final (its Q7).
  - A reversal that takes the receiver below zero is refused as "insufficient funds" (its Q4), and one that touches a closed account as
    "account closed" (`close-account.md` Q4).
  - `transfers-service` keeps the officer and the reason (`reverse-journal-entry.md` Q11).
- States (CLAUDE.md): only COMPLETED → REVERSED, and nothing follows REVERSED. A reversal whose outcome is not
  known yet is no state of the transfer (Q6).
- There are no holds in the MVP, so the receiver can spend the money until the reversal is booked.
- This story needs `send-transfer.md` to be built first. It needs no Phase 2 or 3 work.
- Out of scope, each its own story: a customer asking for a reversal, a bank officer settling a reversal that was refused, partial refunds,
  publishing transfer events, searching for transfers, chargebacks and disputes.
- Open questions in CLAUDE.md: this story touches none of them.

In every rule, unless it says otherwise, Anna held 100.00 EUR, John 0.00 EUR and the FEE account 0.00 EUR. Anna sent John 50.00 EUR as
transfer T1, which is COMPLETED: Anna −50.50, John +50.00, FEE +0.50. Anna then holds 49.50 EUR, John 50.00 EUR and FEE 0.50 EUR.

## Rule 1: Must let only a bank officer reverse a transfer

| Who asks to reverse T1 | Outcome |
|---|---|
| a bank officer | reversed |
| Anna, the sender | refused: "missing permission"; T1 stays COMPLETED |
| a sign-in with the officer's permission and any permission of a customer | refused: "missing permission" (`sign-in.md` Q14); T1 stays COMPLETED |
| someone not signed in, or with an invalid token | refused as not signed in; T1 stays COMPLETED |

- Counter-example: The one where Anna, without the officer's permission, asks to reverse a transfer that does not exist. She is refused as
  "missing permission", the same answer as for T1, so she cannot find out which transfers exist.
- Example: The one where a bank officer looks up T1 by its id. They see it as Anna does, and also every reversal asked for, with its state,
  officer, time and reason. A sign-in with the officer's permission and any permission of a customer does not see T1 as an officer.
- Decided (Q1, 2026-12-28): a bank officer may look up any single transfer by its id, and sees its reversals too, pending and refused ones
  included. It needs the officer's own permission, not the customer's permission to read transfers, because a sign-in with both is refused
  above. This changes `send-transfer.md` Rule 7 and `sign-in.md` Rule 5; both have a note. Rejected: showing the transfer only in the answer
  to the reversal, because an officer told "not known yet" (Rule 6) could not see how it ended.
- Decided (Q2, 2026-12-28): one officer is enough in the MVP, and the record of Rule 7 shows who it was. A known limit: an officer who is
  also a customer has two sign-ins (`sign-in.md` Rule 5), so the bank cannot tell that they reversed their own transfer. Rejected: approval
  by a second officer, always or above an amount, because it adds a request that waits for approval, with its own states.

## Rule 2: Must reverse only a completed transfer

| Transfer | Outcome |
|---|---|
| COMPLETED | reversed |
| REQUESTED or PENDING | refused: "transfer not reversible"; the officer can ask again once it is COMPLETED |
| REJECTED | refused: "transfer not reversible"; nothing was booked, so there is nothing to give back |
| REVERSED, asked with a new request key | refused: "transfer not reversible" (Q4) |
| does not exist | "transfer not found" |

- Counter-example: The one where T1 was booked but the answer came too late, so T1 is still PENDING. The reversal is refused, although the
  money has moved. The recovery job makes T1 COMPLETED, and then it can be reversed.
- Decided (Q3, 2026-12-28): there is no time limit in the MVP, here or in the ledger (`reverse-journal-entry.md` Q8). The receiver's balance
  already decides whether the money can come back. Rejected: 13 months, and a short limit such as 30 days.
- Decided (Q4, 2026-12-28): a transfer that is already REVERSED is refused as "transfer not reversible" when asked with a new key. The officer
  learns that it was done before, and their reason is not silently dropped. Rejected: answering as if their request had worked.

## Rule 3: Must give back the amount and the fee, and then show the transfer as REVERSED

| Transfer | Reversal | Balances afterwards | State |
|---|---|---|---|
| T1: Anna −50.50, John +50.00, FEE +0.50 | Anna +50.50, John −50.00, FEE −0.50 | Anna 100.00, John 0.00, FEE 0.00 | REVERSED |
| T2, sent without a fee (`send-transfer.md` Q7): Anna −0.30, John +0.30 | Anna +0.30, John −0.30 | Anna 0.30, John 0.00 | REVERSED |

- Counter-example: The one where Anna sends key K1 of T1 again after the reversal, within 24 hours. She gets T1 as REVERSED, marked as a
  repeat (`send-transfer.md` Q9). No new transfer is created; to send the money again she uses a new key.
- A transfer is REVERSED only when the ledger has confirmed the reversal, never before.

## Rule 4: Must leave the transfer COMPLETED when the ledger refuses the reversal

| When the reversal of T1 is asked for | Outcome | T1 | Balances |
|---|---|---|---|
| John holds 50.00 EUR | reversed | REVERSED | Anna 100.00, John 0.00, FEE 0.00 |
| John holds 49.99 EUR | refused: "insufficient funds" | COMPLETED | unchanged |
| Anna or John has closed their account | refused: "account closed" | COMPLETED | unchanged |

- Counter-example: The one where the reversal is refused because John holds 49.99 EUR. He then receives 10.00 EUR, and the officer asks
  again with a new key. T1 is reversed, and John keeps 9.99 EUR. A refusal is not final.
- Example: The one where the ledger answers "nothing to reverse" for T1, although T1 is COMPLETED. The two services disagree, which must
  never happen. T1 stays COMPLETED, the officer is told "transfer not reversible", and the bank's operator is alerted.
- Decided (Q5, 2026-12-28): a reversal that the ledger refused is kept, with officer, reason, time and why it was refused. It uses up its
  request key, as a REJECTED transfer does (`send-transfer.md` Q8), so a retry after a lost answer sees the same outcome; trying again needs
  a new key. A request refused before the ledger is asked (Rules 1 and 2, or no reason) is not kept and does not use up its key. Rejected:
  storing nothing, because a retry of a refused request could then suddenly succeed, and nobody could see that a reversal was tried.

## Rule 5: Must reverse a transfer at most once

The request key works as for transfers (`send-transfer.md` Rule 5): remembered for 24 hours, at most 255 characters, kept per officer.

An officer first sent key R1 to reverse T1, and T1 was REVERSED.

| Next request | Outcome |
|---|---|
| the same officer, R1, T1, the same reason (a retry after a lost answer) | T1 as REVERSED, marked as a repeat; booked once |
| the same officer, R1, another transfer or another reason | refused: key already used for another request; nothing booked |
| no key, or a blank key | refused; nothing booked |
| the same officer, R1, T1, 24 hours later | refused: "transfer not reversible"; the key is forgotten, but T1 is REVERSED |

- Example: The one where two officers ask to reverse T1 at the same moment. It is booked once: Anna +50.50, John −50.00, FEE −0.50. One of
  them gets T1 as REVERSED, the other is refused as "transfer not reversible".
- Counter-example: The one where Anna sent John 50.00 EUR twice, as T1 and T3. Reversing T1 leaves T3 COMPLETED, and T3 can be reversed
  on its own.

## Rule 6: Must not treat a late answer from the ledger as a failure

| What happens to the reversal | First answer to the officer | What happens next | T1 at the end |
|---|---|---|---|
| booked, answer too late | not known yet | the recovery job asks again; the ledger returns the reversal it already made | REVERSED, booked once |
| not booked, the ledger is down | not known yet | the recovery job asks again once the ledger is back | REVERSED, or COMPLETED if the ledger refuses |

- Example: The one where the ledger is down when the officer asks, and John spends his 50.00 EUR as soon as it is back. The recovery job is
  refused as "insufficient funds". T1 stays COMPLETED, and the officer can see that the reversal was refused.
- Example: The one where another request to reverse T1, with a new key, arrives while the first is not finished. It is refused as "transfer
  not reversible", because a reversal is already under way.
- Counter-example: The one where the officer signs out before the reversal is finished. It is finished all the same
  (`reverse-journal-entry.md` Rule 7).
- The recovery job works as for transfers (`send-transfer.md` Q10): growing pauses, an alert after one hour, and never a refusal without the
  ledger's answer.
- Decided (Q6, 2026-12-28): T1 stays COMPLETED while the outcome is not known. The reversal is a record of its own, with its own state:
  pending, done or refused. The states in CLAUDE.md stay as they are, and a transfer never goes backwards. Rejected: a new state REVERSING,
  which would have to go back to COMPLETED after a refusal, and going back to PENDING, which would then mean two things, so the recovery job
  could not tell which to retry.

## Rule 7: Must keep who asked for a reversal, when and why

| Reason given | Outcome |
|---|---|
| "Sent twice by mistake, customer called" | reversed; officer, time and reason are kept |
| 501 characters | refused; nothing booked, and the key is not used up |
| none, or blank | refused, in the same way |

- Example: The one where Anna looks up T1 after the reversal. She sees it REVERSED, with the amount and the fee as they were sent, and when
  it was reversed (Q8).
- Counter-example: The one where John looks up T1 after the reversal. It is still "transfer not found" (`send-transfer.md` Rule 7). He sees
  −50.00 EUR in his posting history, with the kind "reversal" and the id of T1.
- The officer is taken from the verified identity, never from the request.
- Decided (Q7, 2026-12-28): a reason is required free text of at most 500 characters. Rejected: a fixed list, because no MVP story reads
  reports from it, and an optional reason.
- Decided (Q8, 2026-12-28): Anna sees only that T1 is REVERSED, and when. She does not see the reason, the officer, or a reversal that is
  pending or was refused. The reason is a note for the bank and may name John or a suspicion, and a refusal would tell her that John has no
  money. Rejected: showing her the reason, or everything except the officer.
