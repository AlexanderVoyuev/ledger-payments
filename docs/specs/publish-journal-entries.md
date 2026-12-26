# Publish Journal Entries

Service: ledger-service
Status: agreed (2026-12-25)

## Story

As a downstream service, I want every booked journal entry published to `ledger.entries` through the outbox of `ledger-service`, so that I
can react to money movements without calling the ledger.

## Constraints

- An event is a fact: it says what was booked, after it was booked. It is never a request, and nobody can refuse it. `ledger-service`
  consumes no events and still calls no other service.
- An event is written to the outbox in the same transaction as its booking, and a relay publishes it afterwards (`integration-rules.md`).
- Entries and postings never change (CLAUDE.md rule 2), so a published event is never corrected or withdrawn. A reversal is a new entry
  with events of its own.
- Nothing in the MVP consumes `ledger.entries`: its first consumer is reconciliation (Phase 3). This story builds the publishing side only,
  and tests read the topic themselves. It needs no Phase 2 or 3 work.
- `ledger.entries` carries the movements of every customer, so it is internal: like the booking command, it cannot be reached from outside
  the internal network.
- Out of scope, each its own story: `transfers.events`, any consumer, events about opening and closing accounts, and holds (Phase 2).
- Open questions in CLAUDE.md: this story settles 4 (key of `ledger.entries`, Q1 here). It does not touch 5.

In every rule, unless it says otherwise, Anna held 100.00 EUR, John 0.00 EUR and the FEE account 0.00 EUR. Transfer T1 was booked as entry
E1: Anna −50.50, John +50.00, FEE +0.50. Every posting is one event (Q1).

## Rule 1: Must publish every booked entry, and nothing that was not booked

| What happens in the ledger | Events published |
|---|---|
| T1 is booked: Anna −50.50, John +50.00, FEE +0.50 | three, one per posting |
| first money: SETTLEMENT −100.00, Anna +100.00 | two |
| T1 is reversed: Anna +50.50, John −50.00, FEE −0.50 | three new ones; those of T1 stay as they are |
| a transfer is refused as "insufficient funds" | none |
| `transfers-service` retries T1 and gets E1 again | none; those of E1 exist already |

- Example: The one where `ledger-service` stops in the middle of booking T1. Either E1 is booked and its three events are published after
  the restart, or nothing is booked and nothing is published. Never one without the other.
- Counter-example: The one where `transfers-service` never got the answer for T1, so the transfer is PENDING there. The events of E1 are
  published all the same: they say what the ledger booked, whatever the transfer's state.
- Decided (Q2, 2026-12-25): the events of a booking are normally published within one second of it. This is a target, not a promise: a
  polling relay meets it easily, and no consumer needs more. Rejected: publishing before the booking is answered (Kafka could then slow down
  or block a booking, against Rule 5), and no target.
- Decided (Q3, 2026-12-25): entries booked before this story is deployed are not published, because none exist outside tests and local
  databases. Rejected: publishing them once, by the migration that creates the outbox.

## Rule 2: Must say in each event what moved, on which account and why

The three events of T1:

| Account | Kind of account | Amount | Balance after | Entry | Postings in the entry | Kind | Transfer |
|---|---|---|---|---|---|---|---|
| Anna's | customer | −50.50 EUR | 49.50 EUR | E1 | 3 | transfer | T1 |
| John's | customer | +50.00 EUR | 50.00 EUR | E1 | 3 | transfer | T1 |
| FEE | fee | +0.50 EUR | 0.50 EUR | E1 | 3 | transfer | T1 |

- Each event also has its own id (Rule 4) and the time the entry was booked, the same time the booking's answer shows.
- Example: The one where a consumer has read two events of E1. They say the entry has 3 postings, so it knows that one is still to come.
  With the third, the amounts sum to 0.00 EUR.
- Counter-example: The one where a bank officer books Anna's first money. Its two events have the kind "first money" and no transfer id. As
  in the posting history, the officer's own request id is not shown (`posting-history.md` Q4).
- Decided (Q1, open question 4 in CLAUDE.md, 2026-12-25): one event per posting, keyed by account id. Kafka keeps order only between
  events with the same key, so each account's events stay in the order of its balance (Rule 3). The price: a consumer that needs the whole
  entry collects its postings by entry id. Rejected: one event per entry, keyed by entry id (two entries on Anna's account could arrive in
  either order), and one event per entry, all under one key (consumers could never share the work).
- Decided (Q4, 2026-12-25): an event carries the fields in the table, its own id and the booking's time, but not who owns the account or
  which officer booked it. That is enough to follow balances without calling the ledger, and no customer or staff id is spread to every
  consumer. A field can be added later (Rule 7), but not taken back. Rejected: adding the owner's customer id, and only the ids (a consumer
  would have to ask the ledger for the rest, against the story).

## Rule 3: Must publish each account's events in the order its balance changed

- Example: The one where Anna holds 100.00 EUR, and T1 (Anna −10.00, John +10.00) and T2 (Anna −20.00, Maria +20.00) arrive at the same
  moment. T1 has the earlier time, but T2 changes Anna's balance first. Her events come as T2 (balance 80.00), then T1 (balance 70.00), the
  order of her posting history (`posting-history.md` Q1).
- Example: The one where the event of T2 cannot be published at the first attempt. The event of T1 on Anna's account waits for it, and does
  not overtake.
- Example: The one where the host of the copy that publishes disappears without closing its connections. Another copy publishes the waiting
  events within one minute, and nobody steps in.
- Counter-example: The one where John's +50.00 of an entry is read before Anna's −50.50 of the same entry. That is allowed: order is
  promised within one account, never between accounts.
- Decided (Q5, 2026-12-25): only one relay publishes the ledger's outbox at a time, and another copy of `ledger-service` takes over if it
  stops. Two relays with `FOR UPDATE SKIP LOCKED` would break this rule: while one still holds Anna's first event, the other skips it and
  publishes her second. `integration-rules.md` said `SKIP LOCKED` and now says this; an ADR records it with the implementation. Rejected:
  several relays, each with its own share of the accounts (more to build, and no measurement asks for it yet), and keeping `SKIP LOCKED`
  while consumers sort the events themselves.
- Decided (Q12, 2026-12-25): another copy takes over within one minute, even if the host of the first one disappears. That is well inside
  the 5 minutes of Q6, so the alert means a real problem and not a takeover. Rejected: leaving it to the database's defaults, which notice
  a lost host only after about two hours.

## Rule 4: Must publish each event at least once, with the same id every time

| What happens | What a consumer reads |
|---|---|
| Kafka takes the event, and the relay notes it as published | the event once |
| Kafka takes the event, and `ledger-service` stops before noting it | the event twice, with the same event id and the same content |
| T2 moves the same amounts between the same accounts as T1 | other events with other ids: two transfers, not a repeat |

- A consumer skips an event whose id it has already handled (`integration-rules.md`), so a repeat never counts money twice. A repeat can
  arrive after later events of the same account; Rule 3 is about the first time each event is published.
- No question here: publishing exactly once to any consumer cannot be promised, and `integration-rules.md` already has consumers skip duplicates.

## Rule 5: Must book as usual while events cannot be published

| Kafka | T1 is sent | Its events |
|---|---|---|
| running | booked | published |
| down | booked, with the same answer as always | kept, and published when Kafka is back |

- Example: The one where Kafka is down for an hour while Anna sends 10.00 EUR and then 20.00 EUR. Both are booked at once. When Kafka is
  back, both sets of events are published without anyone stepping in, and Anna's are in order.
- Example: The one where Kafka is down when `ledger-service` starts. The service starts and books T1 as usual, and publishes its events
  once Kafka is back.
- Counter-example: The one where the ledger's own database is down. Nothing is booked, so there is nothing to publish: the outbox protects
  against losing Kafka, not against losing the ledger.
- Decided (Q6, 2026-12-25): an event that cannot be published is tried again with growing pauses, nothing overtakes it, and an alert is
  raised once the oldest unpublished event is 5 minutes old. A missing event is a missing money movement; a late one is only late. Rejected:
  setting it aside after a number of attempts, which leaves consumers a gap they cannot see.
- Decided (Q7, 2026-12-25): there is no limit to how many events may wait. Bookings go on, and the alert of Q6 tells the operator. Rejected:
  refusing bookings above a limit, which makes Kafka's failure the customers' failure.
- Decided (Q13, 2026-12-25): the alert of Q6 is one ERROR line in the log of `ledger-service`, with the age of the oldest unpublished event
  and the number of waiting events. The alert ends, with one INFO line, once no waiting event is 5 minutes old or older, and the next
  late event raises a new one. It needs nothing that is not built yet. Rejected: a metric alone, which alerts nobody until something
  outside the service watches it, and ending the alert only when nothing waits at all: with steady bookings that moment may never be seen,
  and a second outage would raise no alert.
- Decided (Q14, 2026-12-25): the pauses of Q6 grow from 200 ms to at most 10 seconds, so publishing goes on within about 10 seconds of
  Kafka's return. Rejected: at most 30 seconds or 1 minute, which save a few attempts and make every event later.

## Rule 6: Must keep an event until it is published, and clean it up later

| Event | Outcome |
|---|---|
| published 6 days ago | kept in the outbox |
| published more than 7 days ago | removed from the outbox |
| booked 8 days ago, still not published | kept, however old |

- Counter-example: The one where the events of T1 have been removed from the outbox. Entry E1, its postings and Anna's history are
  unchanged: the outbox is a queue, and the journal is the record.
- Decided (Q8, 2026-12-25): a published event stays in the outbox for 7 days: long enough to look into a problem, and the table stays small.
  Rejected: removing it as soon as it is published (nothing is left to check), and keeping it for ever (a second copy of the journal).
- Decided (Q9, 2026-12-25): `ledger.entries` keeps its events without a limit, until the first consumer's spec decides otherwise. That
  consumer arrives in Phase 3 and can then read from the first published entry without calling the ledger. Rejected: Kafka's default of 7
  days with a way to publish old entries again, which is a story of its own.

## Rule 7: Must keep the format of events readable for existing consumers

| Change to the event | Outcome |
|---|---|
| a new optional field is added | allowed; existing consumers ignore it |
| a field is removed or renamed, or its meaning changes | refused by the build; it needs a new version of the event |

- Every event names its type and version. The format is a JSON Schema in the shared `events-contract` module (CLAUDE.md), and every event
  the ledger publishes is checked against it in the tests.
- Every field that the ledger publishes is described in the contract, so a consumer never has to guess what it means.
- Counter-example: The one where Phase 2 adds a new kind of booking, such as a payout. That is not a new version (Q10).
- Counter-example: The one where Phase 2 books on a new kind of account, such as FX. That is not a new version either (Q16).
- Decided (Q10, 2026-12-25): the contract says that new kinds of booking may appear, and a consumer must accept one it does not know: the
  money still moved, and the amount and balance are readable without knowing the kind. Rejected: a fixed list of kinds, where each new kind
  is a new version that every consumer must adopt first.
- Decided (Q11, 2026-12-25): the trace context (`traceparent`) is left out now and comes with the tracing story, because tracing is not in
  the build yet. It is a header, so adding it later breaks no consumer. Rejected: bringing tracing into this story, which makes it much
  larger.
- Decided (Q15, 2026-12-26): the type is `POSTING_BOOKED` and the first version is 1, in the fields `type` and `version` of the event
  itself. The schema checks them like every other field, and a stored event still says what it is. Rejected: Kafka headers, which the
  schema cannot check and a stored event can lose, and the name `ENTRY_BOOKED`, because an entry of three postings has three events.
- Decided (Q16, 2026-12-26): the same holds for kinds of account. The contract says that new ones may appear, such as FX in Phase 2, and a
  consumer must accept one it does not know: the amount and balance are read the same way for every kind. Rejected: a fixed list of kinds,
  where the first FX account is a new version that every consumer must adopt first.
