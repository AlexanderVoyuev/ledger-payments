# Publish Transfer Events

Service: transfers-service
Status: agreed (2026-12-31)

## Story

As a downstream service, I want to be told how every transfer ended, and when one is reversed, through `transfers.events`, so that I can
react to transfers without asking `transfers-service`.

## Constraints

- An event is a fact: it says what became of a transfer, after it was stored. It is never a request, and nobody can refuse it.
  `transfers-service` consumes no events.
- An event is written to the service's own outbox in the same transaction as the change of the transfer, and a relay publishes it afterwards
  (CLAUDE.md, `integration-rules.md`). No transaction is open while the ledger is asked (`send-transfer.md`).
- The outcomes come from two agreed specs and do not change here: COMPLETED and REJECTED (`send-transfer.md`), and REVERSED
  (`reverse-transfer.md`). Nothing changes in what a customer or a bank officer sees.
- `ledger.entries` says which money moved on which account (`publish-journal-entries.md`). `transfers.events` says what became of a customer's
  request, which includes transfers that moved no money.
- `transfers.events` carries the transfers of every customer, so it is internal, like `ledger.entries`: it cannot be reached from outside the
  internal network.
- Its first real consumer is AML (Phase 3). This story builds the publishing side only and needs no Phase 2 or 3 work.
- Out of scope, each its own story: any consumer (Q9), tracing (`publish-journal-entries.md` Q11), and events about payouts (Phase 2).
- Open questions in CLAUDE.md: this story does not touch 5, which is about HTTP contracts. Events are checked against a JSON Schema.

In every rule, unless it says otherwise, Anna held 100.00 EUR, John 0.00 EUR and the FEE account 0.00 EUR. Anna sent John 50.00 EUR as
transfer T1, which is COMPLETED: Anna −50.50, John +50.00, FEE +0.50.

## Rule 1: Must publish how every transfer ended, and nothing that is not decided yet

| What happens to the transfer | Events published |
|---|---|
| T1 is booked: Anna −50.50, John +50.00, FEE +0.50 | one: completed |
| Anna holds 50.49 EUR and sends 50.00 EUR; the ledger refuses it as "insufficient funds" | one: rejected |
| T1 is reversed: Anna +50.50, John −50.00, FEE −0.50 | one more: reversed; the first one stays as it is |
| the ledger's answer comes too late, so the transfer is PENDING | none yet; one when the recovery job has finished it |
| Anna sends T1 again with the same request key | none; the event of T1 exists already |
| the request is refused before there is a transfer, such as 0.00 EUR or "account not found" | none |
| the ledger refuses to reverse T1, so T1 stays COMPLETED | none (Q2) |

- Example: The one where `transfers-service` stops while it stores the ledger's answer for T1. Either T1 is COMPLETED and its event is
  published after the restart, or T1 is not finished and nothing is published. The recovery job then finishes T1, and its event follows. There
  is never one without the other.
- Example: The one where Anna's request and the recovery job both get the ledger's answer for T1. T1 is completed once, and there is one
  event.
- Counter-example: The one where the ledger has booked T1, but its answer was lost. The events of `ledger.entries` are already published, and
  the one of T1 is not, because `transfers-service` does not know the outcome yet. The two topics promise no order between them.
- Decided (Q1, 2026-12-31): only the outcomes are published: completed, rejected and reversed. Each is final when it happens, so a consumer
  never has to guess what a half-finished transfer means. Rejected: every change, because "pending" only says that this service does not know
  yet; and only completed and reversed, because AML would not see that someone tries again and again with too little money.
- Decided (Q2, 2026-12-31): a reversal that the ledger refused is not published. Nothing changed for T1, and a bank officer sees it in the
  look-up. An event of its own can be added later (Rule 7). Rejected: publishing it, which tells every consumer that John no longer has the
  money. Anna is not told that either (`reverse-transfer.md` Q8).

## Rule 2: Must say in each event what was sent and how it ended

The events of three transfers, all from Anna to John:

| Transfer | Event | Amount | Fee | Why | Time |
|---|---|---|---|---|---|
| T1 | completed | 50.00 EUR | 0.50 EUR | | when it was booked (Q5) |
| T1, reversed later | reversed | 50.00 EUR | 0.50 EUR | | when the reversal was booked (`reverse-transfer.md` Q13) |
| T2, sent with too little money | rejected | 50.00 EUR | 0.50 EUR | "insufficient funds" | when the refusal was stored |
| T3, all of her 0.30 EUR | completed | 0.30 EUR | 0.00 EUR | | when it was booked (Q5) |

- Each event also has its own id (Rule 4), the transfer's id, both accounts, and when Anna asked for the transfer.
- The fee of a rejected transfer is what it would have cost. Nothing was debited.
- Example: The one where a consumer reads only the reversed event of T1, and never read the completed one. It still knows the accounts, the
  amount and the fee, because each event says everything about its transfer.
- Counter-example: The one where a bank officer reversed T1 with the reason "Sent twice by mistake, customer called". The event says neither
  who reversed it nor why: the reason is a note for the bank and may name John or a suspicion (`reverse-transfer.md` Q8).
- Decided (Q4, 2026-12-31): an event names the accounts, but no customer, as for `ledger.entries` (`publish-journal-entries.md` Q4). A field
  can be added later, but not taken back. The price: events published before then stay without it, and AML may have to ask who owns an account.
  Rejected: the sender's customer id, which would go to every consumer from the start; and the receiver's too, which `transfers-service` does
  not keep.
- Decided (Q5, 2026-12-31): the time of a completed transfer is when the ledger booked it, as for a reversal (`reverse-transfer.md` Q13).
  Example: the ledger booked T1 at 10:00:00, its answer was lost, and the recovery job learned of it at 10:00:05. The event says 10:00:00, as
  Anna's posting history and `ledger.entries` do. `transfers-service` has to read this time, which it ignored before. It writes
  the time into the event and does not keep it with the transfer, because nothing else needs it (since 2027-01-01). A booking answer without
  it decides nothing, so the transfer is PENDING and the recovery job asks again (`send-transfer.md` Rule 6 has a note). Rejected: 10:00:05,
  which after an outage can be hours too late; and both times, which are nearly always the same.

## Rule 3: Must publish the events of one transfer in the order they happened

- Example: The one where T1 is completed and reversed a moment later. Every consumer reads "completed" first, then "reversed", even if several
  copies of `transfers-service` are running.
- Example: The one where the completed event of T1 cannot be published at the first attempt. The reversed event waits for it, and does not
  overtake.
- Counter-example: The one where Anna sends T1 and then T2, and a consumer reads the event of T2 first. That is allowed: order is promised within
  one transfer, never between transfers. The times in the events tell which came first.
- Decided (Q3, 2026-12-31): the key is the transfer id, as in ADR 7 and the design document, so the events of one transfer stay in order. An
  event has everything a consumer needs about its transfer. Rejected: the sender's account as the key. AML could then count Anna's transfers
  in order, but those John receives from different senders would still arrive in any order.

## Rule 4: Must publish each event at least once, with the same id every time

| What happens | What a consumer reads |
|---|---|
| Kafka takes the event, and the relay notes it as published | the event once |
| Kafka takes the event, and `transfers-service` stops before noting it | the event twice, with the same event id and the same content |
| Anna sends the same amount to John again with a new request key | another event with another id: two transfers, not a repeat |

- In the last row Anna held 101.00 EUR, enough for both transfers with their fees, so both are completed (since 2027-01-01).
- A consumer skips an event whose id it has already handled (`integration-rules.md`). A repeat can arrive after a later event of the same
  transfer: Rule 3 is about the first time each event is published.
- No question here: it is the same promise as `publish-journal-entries.md` Rule 4.

## Rule 5: Must send and reverse transfers as usual while events cannot be published

| Kafka | Anna sends 50.00 EUR | Its event |
|---|---|---|
| running | COMPLETED | published |
| down | COMPLETED, with the same answer as always | kept, and published when Kafka is back |

- Example: The one where Kafka is down while T1 is sent and then reversed. Both work at once. When Kafka is back, both events are published
  without anyone stepping in, in order.
- Example: The one where Kafka is down when `transfers-service` starts. The service starts, sends T1 as usual, and publishes its event once
  Kafka is back.
- Example: The one where a transfer is PENDING while Kafka is down. The recovery job finishes it as usual. Its event, and those that were
  waiting before it, are published when Kafka is back.
- Counter-example: The one where the ledger is down as well. The transfer is PENDING, so there is no event that waits for Kafka. No alert
  about late events is raised; `send-transfer.md` Q10 has its own alert for the transfer.
- Decided (Q7, 2026-12-31): the decisions about publishing `ledger.entries` (`publish-journal-entries.md`) hold here too, for the same reasons,
  and two services that behave alike are easier to run:
  - normally published within one second, as a target (its Q2);
  - one relay publishes at a time, and another copy takes over within one minute (its Q5, Q12);
  - an event that cannot be published is tried again, with pauses from 200 ms to 10 seconds, and nothing overtakes it (its Q6, Q14);
  - one ERROR line once the oldest waiting event is 5 minutes old, and one INFO line when that is over (its Q13);
  - no limit to how many events may wait (its Q7);
  - published events stay in the outbox for 7 days (its Q8), and the topic keeps its events without a limit, until the first consumer's spec
    decides otherwise (its Q9).

  Rejected: keeping the events in the topic for a limited time, such as 90 days, because AML would start without the older transfers; and
  several relays at once, which break Rule 3 unless each has its own share of the transfers.

## Rule 6: Must keep an event until it is published, and clean it up later

| Event | Outcome |
|---|---|
| published 6 days ago | kept in the outbox |
| published more than 7 days ago | removed from the outbox |
| stored 8 days ago, still not published | kept, however old |

- Counter-example: The one where the events of T1 have been removed from the outbox. T1 is unchanged, and Anna can still look it up: the outbox
  is a queue, and the transfer is the record.
- The 7 days are part of Q7.
- Decided (Q8, 2026-12-31): transfers that ended before this story is deployed are not published, because they exist only in tests and local
  databases (as `publish-journal-entries.md` Q3). One that is reversed afterwards gets its reversed event alone, which says everything about it
  (Rule 2). Rejected: publishing them once, by the migration that creates the outbox.

## Rule 7: Must keep the format of events readable for existing consumers

| Change to an event | Outcome |
|---|---|
| a new optional field is added | allowed; existing consumers ignore it |
| a field is removed or renamed, or its meaning changes | refused by the build; it needs a new version of the event |

- Every event names its type and version. The format is a JSON Schema in the shared `events-contract` module, which describes every field in
  words, and every event is checked against it in the tests, as for `ledger.entries` (`publish-journal-entries.md` Rule 7, Q15).
- Counter-example: The one where Phase 2 adds a new reason for a rejection. That is not a new version: the contract says that new reasons may
  appear, and a consumer must accept one it does not know, because the transfer was still rejected (as `publish-journal-entries.md` Q10).
- Counter-example: The one where a later story adds a new type of event. The contract says that a consumer skips a type it does not know.
- Decided (Q6, 2026-12-31): one type of event per outcome: `TRANSFER_COMPLETED`, `TRANSFER_REJECTED` and `TRANSFER_REVERSED`. Each has exactly
  its own fields, so only a rejected one has a reason, and a consumer picks the types it needs. Rejected: one type with the new state as a
  field, because its schema says less about which fields belong together.

## Beyond this story

- Decided (Q9, 2026-12-31): this story has no consumer, and the tests read the topic. The design document plans a small demo consumer in the
  MVP, but the services and the build order in CLAUDE.md have none. Whether the MVP gets one is decided when the UI is done: a consumer needs a
  service, a purpose and a spec of its own. Rejected: ruling it out now, and building it in this story, which makes it much larger.
