---
paths:
  - "backend/*/src/main/java/**/application/service/**"
  - "backend/*/src/main/kotlin/**/application/service/**"
  - "backend/*/src/main/java/**/adapter/out/ledger/**"
  - "backend/*/src/main/kotlin/**/adapter/out/ledger/**"
  - "backend/*/src/main/java/**/adapter/out/messaging/**"
  - "backend/*/src/main/kotlin/**/adapter/out/messaging/**"
  - "backend/*/src/main/java/**/adapter/in/messaging/**"
  - "backend/*/src/main/kotlin/**/adapter/in/messaging/**"
  - "backend/*/src/main/java/**/adapter/in/scheduling/**"
  - "backend/*/src/main/kotlin/**/adapter/in/scheduling/**"
---

# Use cases, service calls and events

Commands are synchronous REST (`RestClient` HTTP interfaces). Facts are Kafka events.

## Use cases (`application/service`)

- `@Service` + `@Transactional`, orchestration only: load through outbound ports, let the domain decide, save. These are the only Spring
  annotations allowed here (`HexagonalArchitectureTests`).
- Never hold a database transaction open across an HTTP call: commit the REQUESTED transfer, call, then update the state.
- Never send to Kafka from a use case. Write the event to the service's own outbox in the same transaction as the state change.

## Calls to ledger-service (`adapter/out/ledger`)

- Send `Idempotency-Key` = the caller's own id (the transfer id). `ledger-service` stores it as the entry's source id.
- Within a customer's request, all calls together get 1.5 seconds, and none is retried (`send-transfer.md` Q16).
  `LedgerClient.answeringWithin` sets that limit; `TimeLimit` applies it to every request, the sign-in included.
- Every call has a timeout (connect 500 ms, read 2 s), and later a Resilience4j circuit breaker, which is not built yet. The recovery job
  retries, with the pauses of ADR 7. Only idempotent calls are retried.
- **A timeout is not a failure**: the booking may have happened. The transfer becomes PENDING (202), never REJECTED.
  The same goes for a 201 that does not say when the transfer was booked (`bookedAt`), because its event says that time
  (`publish-transfer-events.md` Q5).
- A reversal sends the transfer's id as its key too, and no body: the ledger builds the mirror. Without an answer the reversal stays pending
  (202) and the transfer COMPLETED. Only a 422 with `INSUFFICIENT_FUNDS`, `ACCOUNT_CLOSED` or `ENTRY_NOT_FOUND` refuses it
  (`reverse-transfer.md` Rules 4 and 6). A 201 must say when the reversal was booked (`bookedAt`), because the sender sees that time (its
  Q13); one that does not is no answer either. `ENTRY_NOT_FOUND` for a completed transfer means that the two services disagree, so
  `LedgerHttpClient` alerts the operator with an ERROR line each time.
- Look the customer's key up before any call to the ledger, so a repeat is answered while the ledger is down. If the ledger does not answer
  the look-up of the accounts, or cannot name its fee accounts, no booking was asked for: 503, nothing stored, the key unused
  (`send-transfer.md` Q13).

## Recovery job (`adapter/in/scheduling`)

- Every copy of the service looks every second for transfers that are due (`RecoveryJob`).
- Retries PENDING transfers through an inbound port, with the same key. It never creates a new one.
- A customer's request and the job can ask about the same transfer: both store the answer through `TransferOutcome.decide`, which keeps the
  first outcome (`publish-transfer-events.md` Rule 1). A booking of a transfer that is stored as REJECTED is an error, never ignored.
- Retries pending reversals in the same way, with the same pauses (`UnfinishedReversalRepository`, `reverse-transfer.md` Rule 6).
  An officer's request and the job can ask about the same reversal: both store the answer through `ReversalOutcome.decide`, which keeps
  the first outcome (Q12).
- Also retries REQUESTED transfers older than a minute: a crash between saving the transfer and calling `ledger-service` leaves them.
- Takes them with `FOR UPDATE SKIP LOCKED`, keeps trying with growing pauses until the ledger answers, and alerts after one hour. It never
  marks a transfer REJECTED without the ledger's answer (`send-transfer.md` Q10).
- The alerts (`UnfinishedTransferAlert`, `UnfinishedReversalAlert`) are ERROR lines, once for each transfer or reversal that turns an hour
  old, so a stuck one does not hide the next (`LateAnswers`). Each names the ten oldest, a reversal by its transfer. They run at a fixed
  rate: the job can hold the thread of the fixed-delay tasks while the ledger does not answer.
- Takes the transfer that has waited longest for its turn, not the oldest one, or transfers without an answer would hold up the others.
- Taking a transfer sets its next time in the same statement (`UnfinishedTransferRepository`, `RecoverySchedule`). Commit it before the
  ledger is asked.
- A customer's retry with the same key never calls `ledger-service`: it returns the current state. Only the recovery job finishes a PENDING
  transfer (ADR 7). If the transfer is still REQUESTED, the retry waits for it, until 1.5 seconds after it was created
  (Q17, `transfer.ledger-wait` in `application.yaml`).

## Events (`adapter/*/messaging`)

- A polling relay publishes the outbox to `ledger.entries` or `transfers.events`.
- In `transfers-service`, `TransferOutcome` and `ReversalOutcome` store an outcome and its event in one transaction, through
  `TransferEventPublisher`. A PENDING transfer and a refused reversal have no event (`publish-transfer-events.md` Rule 1, Q2). An event says
  everything about its transfer, with the field names of the API, but names no customer and no officer (Rule 2, `TransferEvent`).
- In both services, `OutboxCleanup` removes an event 7 days after it was published, and never an unpublished one (Q8).
- In both services only one relay publishes at a time, never several with `SKIP LOCKED`: they would publish the events of one account, or
  of one transfer, out of order (`publish-journal-entries.md` Rule 3, Q5; `publish-transfer-events.md` Rule 3, Q7). It holds a session
  lock, and reads and marks events in that same session (ADR 11). An event that cannot be published is retried, and nothing overtakes it
  (Q6). After a failed send both relays pause, from 200 ms up to 10 seconds (Q14).
- In both services, `OutboxAlert` logs one ERROR line when the oldest waiting event is 5 minutes old (Q13). Schedule it, and anything else
  that must run while the relay hangs, with `fixedRate`: Spring runs all `fixedDelay` tasks on one thread. In `transfers-service` it goes by
  `outbox_event.stored_at`, not by the times in the event: the ledger may have booked the transfer hours before its event was stored.
- In `transfers-service` the relay has a scheduler of its own (`RelaySchedulingConfiguration`): while Kafka does not answer, the recovery
  job must go on, and the other way round (`publish-transfer-events.md` Rule 5).
- `ledger.entries` has one event per posting, keyed by account id (Q1), and keeps its events without a limit (Q9): `EntriesTopic` sets that
  on the topic every minute, whoever created it. `TransferEventsTopic` does the same for `transfers.events`
  (`publish-transfer-events.md` Q7).
- Consumers record processed event ids and skip duplicates.
- Event schemas live in the versioned `events-contract` module, one file per version: `<topic>/<type>.v<N>.schema.json`. Never share domain
  classes. Every event names its `type` and `version` in its body, and the tests check it against its schema. The schema describes every
  field in words. A new optional field, kind of booking, kind of account or reason for a rejection goes into the same version; any other
  change is a new version in a new file (`publish-journal-entries.md` Rule 7, `publish-transfer-events.md` Rule 7).
- W3C `traceparent` travels in HTTP and Kafka headers (in `ledger.entries` once tracing is built, `publish-journal-entries.md` Q11). The
  trace id is in every log line.
