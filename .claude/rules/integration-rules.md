---
paths:
  - "backend/*/src/main/java/**/application/service/**"
  - "backend/*/src/main/java/**/adapter/out/ledger/**"
  - "backend/*/src/main/java/**/adapter/out/messaging/**"
  - "backend/*/src/main/java/**/adapter/in/messaging/**"
  - "backend/*/src/main/java/**/adapter/in/scheduling/**"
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
- Every call has a timeout (connect 500 ms, read 2 s), at most 3 retries with jittered backoff, and a Resilience4j circuit breaker. Only
  idempotent calls are retried.
- **A timeout is not a failure**: the booking may have happened. The transfer becomes PENDING (202), never REJECTED.

## Recovery job (`adapter/in/scheduling`)

- Retries PENDING transfers through an inbound port, with the same key. It never creates a new one.

## Events (`adapter/*/messaging`)

- A polling relay (`FOR UPDATE SKIP LOCKED`) publishes the outbox to `ledger.entries` or `transfers.events`.
- Consumers record processed event ids and skip duplicates.
- Event schemas live in the versioned `events-contract` module. Never share domain classes.
- W3C `traceparent` travels in HTTP and Kafka headers. The trace id is in every log line.
