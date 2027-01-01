# 7. `transfers-service` is written in Kotlin, with jOOQ on virtual threads

- Status: accepted
- Date: 2026-12-21
- Service: `transfers-service`
- Deciders: Oleksandr Voiuiev

## Context

`ledger-payments` is a portfolio project. One service is written in Kotlin, to show production-quality Kotlin beside Java and Spring.
`transfers-service` is the candidate: it owns transfer requests, idempotency keys and transfer state, and it never writes money
(CLAUDE.md, "Services").

What matters most for this service:

1. **Correctness of money movement.** No lost, duplicated or partial transfers, even under concurrency, retries and timeouts.
2. **Interview value.** Reviewers are mostly senior Java and Spring interviewers, so the choices must be easy to defend and recognise.
3. **Idiomatic Kotlin.** The code should look like Kotlin, not Java with different syntax.
4. **Consistency with the other services.** The same build, Docker setup, security, error format, observability and architecture rules.

Already decided for the project, and kept here:

- Java 25 toolchain, Spring Boot 4.2, PostgreSQL, Flyway, Docker Compose until after the MVP.
- Commands between services are synchronous REST; facts are Kafka events written through the service's own outbox (CLAUDE.md).
- `ledger-service` is the only service that writes money and calls no other service. A booking is a list of balanced postings, fee
  included, made with the calling service's own identity (`book-journal-entry.md` Q1, Q11).
- Hexagonal architecture, enforced by `HexagonalArchitectureTests` with ArchUnit (ADR 3).
- The behaviour is in `docs/specs/send-transfer.md`.

## Decision

Build `transfers-service` with **Kotlin on Spring Boot 4.2**, **Spring MVC on virtual threads**, and **jOOQ** for data access. The domain
model is plain Kotlin. Do not use Ktor, WebFlux, coroutines or R2DBC.

### Stack

| Layer | Choice | Notes |
|---|---|---|
| Language and runtime | Kotlin 2.4 on the Java 25 toolchain | Context parameters are stable in 2.4. Use them sparingly, for example for a `Clock`. |
| Framework | Spring Boot 4.2 (Spring Framework 7), `kotlin("plugin.spring")` | JSpecify gives Spring APIs null-safe Kotlin types. Constructor injection only. |
| Web | Spring MVC with `spring.threads.virtual.enabled=true` | Blocking code on virtual threads, so `@Transactional` and locks behave predictably. |
| Persistence | PostgreSQL, Flyway, jOOQ 3.21 with Kotlin code generated from the Flyway schema | Every lock is visible in the SQL: `INSERT … ON CONFLICT DO UPDATE … WHERE`, `FOR UPDATE SKIP LOCKED`. |
| Domain model | `@JvmInline value class` for ids, `data class Money`, `sealed interface` for states and results | Only the JDK and the Kotlin standard library. |
| Calls to `ledger-service` | Spring HTTP interface clients (`RestClient`) with Resilience4j | Connect 500 ms, read 2 s, and 1.5 s for all calls of a customer's request, without retries (`send-transfer.md` Q16); the recovery job retries with jittered backoff; a circuit breaker (`integration-rules.md`). |
| Events | Transactional outbox and a polling relay to `transfers.events`, through Spring Kafka | Arrives with the events story, as CLAUDE.md says: added with the first code that needs it. |
| Serialization | Jackson 3 with `jackson-module-kotlin` | One JSON contract with the Java services. Event schemas live in `events-contract`; no domain classes are shared. |
| Errors | RFC 9457 `ProblemDetail` with `code` and `traceId` | The same codes and mapping as the other services (`web-rules.md`). |
| Observability | Micrometer metrics and tracing, OpenTelemetry export | One trace per transfer, across the HTTP call and later the Kafka hop. |
| Tests | JUnit Jupiter, Kotest assertions and property tests, MockK with springmockk, Testcontainers | See "Testing" below. |
| Build and quality | Gradle Kotlin DSL, a Kotlin convention plugin in `backend/buildSrc`, detekt, ktlint, Kover | Versions are pinned in `buildSrc`, as for the other services. detekt is 2.0.0-alpha.7: stable 1.23 is built with Kotlin 2.0 and supports JDK 21 at most. |

## Design

### Hexagonal layout

The same layout and package root as every service (CLAUDE.md, "Architecture"), with Kotlin sources:

```
backend/transfers-service/src/main/kotlin/io/github/alexandervoyuev/ledgerpayments/transfers/
├── domain/model/              Transfer, TransferState, Money, ids, Fee with the fee rule, TransferRejection
├── domain/service/            business rules in plain classes that belong to no single model class; none yet
├── application/port/in/       SendTransferUseCase, FindTransferQuery, RecoverPendingTransfersUseCase
├── application/port/out/      TransferRepository, LedgerClient (accounts and bookings), later OutboxPort
├── application/service/       @Service + @Transactional, orchestration only
├── adapter/in/web/            controller, DTOs, ProblemDetail mapping
├── adapter/in/scheduling/     recovery job
├── adapter/out/persistence/   jOOQ repositories
├── adapter/out/ledger/        HTTP client for ledger-service
└── adapter/out/messaging/     outbox writer and relay (events story)
```

`HexagonalArchitectureTests` stays ArchUnit, rewritten in Kotlin. ArchUnit reads bytecode, so its rules work unchanged, except that the
domain may also depend on `kotlin..` (the standard library) and `org.jetbrains.annotations..`.

### Domain model in Kotlin

```kotlin
@JvmInline value class TransferId(val value: UUID)
@JvmInline value class AccountId(val value: UUID)

data class Money(val minor: Long, val currency: Currency) {
    init { require(minor >= 0) { "An amount is never negative" } }

    operator fun plus(other: Money): Money {
        require(currency == other.currency) { "Currency mismatch" }
        return Money(Math.addExact(minor, other.minor), currency)
    }
}

sealed interface TransferState {
    data object Requested : TransferState
    data object Pending : TransferState
    data object Completed : TransferState
    data class Rejected(val reason: TransferRejection) : TransferState
    data object Reversed : TransferState          // reversal story
}

sealed interface TransferRejection {
    data object InsufficientFunds : TransferRejection
    data object AccountClosed : TransferRejection
    data object CurrencyMismatch : TransferRejection
}
```

- States are those of CLAUDE.md: REQUESTED → COMPLETED, REJECTED or PENDING; PENDING → COMPLETED or REJECTED; COMPLETED → REVERSED.
- `Currency` is this service's own type: EUR and USD, each with its ISO 4217 exponent. Amounts are `Long` minor units. Never `Double`, and
  never `BigDecimal` for an amount.
- Transitions are methods on `Transfer` that return a new `Transfer` or a sealed result. A `when` over the sealed types has no `else`, so
  a new state fails at compile time.
- Expected business outcomes are values (sealed results). Exceptions are for faults: invalid input, a missing account, infrastructure.
- `TransferRejection` holds only what is stored as REJECTED (`send-transfer.md` Q2). "Account not found", "same account" and invalid
  amounts create no transfer, so they are not states.
- Arrow is not used: plain sealed types are enough and easier for Java reviewers to read.

### Transfer flow (MVP)

The flow follows CLAUDE.md and `send-transfer.md` Q1: `transfers-service` asks `ledger-service` to book and waits for the answer. A
database transaction is never held open across an HTTP call.

1. `POST /api/v1/transfers`, routed by the gateway, with an `Idempotency-Key` header.
2. Check the request: the amount is above zero, the currency is known, sender and receiver differ. Then look the key up. If the customer
   already used it, answer as step 3 does for a key that exists, without asking the ledger. Otherwise ask `ledger-service` for both accounts
   (owner, status, currency, available balance) with `GET /internal/customer-accounts/{id}` and the service's own identity
   (`open-account.md` Rule 8). The sender must be Anna's, and the receiver a customer account; otherwise "account not found", and
   nothing is stored. If the ledger does not answer, the answer is 503 `TEMPORARILY_UNAVAILABLE`, nothing is stored, and the key stays
   unused (`send-transfer.md` Q13).
3. **Transaction 1:** claim the key for the customer with `INSERT … ON CONFLICT DO UPDATE`, which replaces only a key
   that was forgotten after 24 hours; the look-up in step 2 does not replace this, because two identical requests can both pass it. If it
   exists with the same body, return the transfer's current state, marked as a repeat (`send-transfer.md` Q9); with another body, refuse
   it as "key already used". A retry that finds the transfer still REQUESTED waits first, see "A retry at the same moment". Otherwise
   calculate the fee (0.50 in the transfer's currency, or none when the balance is at most the fee and the transfer sends all of it, Q7),
   pick the fee sub-account from the transfer id, and insert the transfer as REQUESTED. Commit.
4. **Call** `POST /internal/bookings` with `Idempotency-Key` = the transfer id and the postings: sender −(amount + fee), receiver
   +amount, fee sub-account +fee (no fee posting when the fee is zero). It uses the service's own identity.
5. **Transaction 2:** booked → COMPLETED; refused (insufficient funds, account closed, currency mismatch) → REJECTED with its reason;
   timeout, connection failure or open circuit → PENDING, answered as accepted but not finished. The update only moves a transfer that is
   still REQUESTED or PENDING, so a late answer cannot overwrite the recovery job.
6. **Recovery job:** takes PENDING transfers, and REQUESTED ones older than a minute (left by a crash between steps 3 and 4), with
   `FOR UPDATE SKIP LOCKED`. It calls step 4 again with the same transfer id, then commits step 5. It keeps trying with growing pauses
   until the ledger answers, and alerts after one hour; it never marks a transfer REJECTED without the ledger's answer (Q10).
   The times (decided 2026-12-29, `RecoverySchedule`): a PENDING transfer is due 5 seconds after it was created, then after pauses of
   10, 20 and 40 seconds, and from then on every minute. One `UPDATE` takes a transfer and sets its next time, so no other job takes it
   meanwhile, no transaction is open while the ledger is asked, and a transfer whose job crashed comes back by itself.
7. A retry by the customer never calls `ledger-service`. It returns the transfer's current state, so the recovery job is the only thing
   that finishes a PENDING transfer, and `ledger-service` books each transfer at most once anyway (`book-journal-entry.md` Rule 5).

With the events story, step 5 also writes `TRANSFER_COMPLETED` or `TRANSFER_REJECTED` to the outbox in the same transaction, and the relay
publishes it to `transfers.events`, keyed by the transfer id. A reversal writes `TRANSFER_REVERSED` in the same way
(`publish-transfer-events.md` Q6).

### Concurrency and consistency

- **Idempotency:** a key unique per customer, claimed by the database, and kept with its transfer. 20 identical requests at once create one
  transfer (`test-rules.md`, "Parallel duplicates").
- **A retry at the same moment** (decided 2026-12-29): both requests get the same answer (`send-transfer.md` Q17), so a retry that finds
  the transfer REQUESTED looks it up again every 50 ms. It stops 1.5 seconds after the transfer was created, the limit of Q16, and then
  answers with the state it finds (Q9); both times are set in `application.yaml` (`transfer.ledger-wait`). So a retry after a crash does not wait. No transaction or lock is held meanwhile, and the ledger
  is not asked. Rejected: a lock that the first request holds until it is finished, because that keeps a transaction open across the HTTP
  call; and `LISTEN/NOTIFY`, which needs a connection of its own to save at most 50 ms.
- **One booking per transfer:** the transfer id is the booking's request id in `ledger-service`, so retries by the request and by the
  recovery job meet at the same booking.
- **No dual writes:** a state change and its event commit together through the outbox.
- **State updates:** a guarded `UPDATE … WHERE state IN (…)`, so two finishers cannot both move a transfer.
- **Isolation:** `READ COMMITTED` and explicit row locks. Accounts are locked only in `ledger-service`, in sorted id order; this service
  locks no accounts.

### jOOQ code generation

Decided on 2026-12-28: the generated Kotlin code is **committed**, in `transfers-service/src/generated/kotlin`. After a migration changes,
`./gradlew :transfers-service:updateJooq` migrates a Testcontainers PostgreSQL with Flyway, generates from it and replaces the committed
code. `checkJooq`, a part of `check`, generates again and fails if the result differs, so CI and a local `check` both catch code that is
out of date. `bootJar`, which the `Dockerfile` runs, only compiles the code, so it needs no database.

The reason is the `Dockerfile`: it builds the jar inside `docker build`, where Testcontainers finds no Docker daemon. Rejected: building
the jar outside `docker build`, because then `docker compose up --build` alone no longer starts the backend, and one service would be
built differently from the others.

### Testing

`test-rules.md` applies, with these Kotlin equivalents:

| Level | Tooling | What it proves |
|---|---|---|
| Domain | JUnit Jupiter, Kotest assertions, no Spring | State transitions, the fee rule, `Money` |
| Property | Kotest property testing | Any sequence of requests and retries with the same key creates at most one transfer and one booking |
| Repository | Testcontainers PostgreSQL, never H2, as the app role | jOOQ queries, constraints, `ON CONFLICT`, `SKIP LOCKED` |
| Web | `@WebMvcTest` with `@MockkBean` for the in-ports | Mocks only here and at ports, never on the domain or in acceptance tests |
| Acceptance | `@SpringBootTest` + MockMvc, Testcontainers, WireMock for `ledger-service` | `send-transfer.md`, one `@Nested` class per rule |
| Failure | Toxiproxy between the two services | Timeouts and retries cause 0 double bookings |
| Architecture | ArchUnit `HexagonalArchitectureTests` | The dependency rules of ADR 3 |

## Alternatives considered

| Option | Why not chosen |
|---|---|
| **Transfers booked through Kafka** (every transfer PENDING, `ledger-service` replies with a message) | Hides the outcome from the first answer, changes the agreed booking spec, and makes `ledger-service` a consumer. Rejected in `send-transfer.md` Q1. |
| **Spring Data JPA and Hibernate** | Fights Kotlin (`open` classes, the no-arg plugin, mutable `var` fields, lazy loading) and hides the SQL and locking the design needs to show. |
| **Exposed 1.x** | A strong Kotlin-native option with Spring Boot 4 support. jOOQ is better known among Java employers and generates code from the real schema. |
| **Spring Data JDBC** | Simpler, but weaker for custom locking queries and batch inserts. |
| **WebFlux, coroutines and R2DBC** | Reactive transactions make strong consistency harder to reason about, and there is no throughput need at this scale. |
| **Ktor** | Breaks consistency with the Spring services (security, configuration, observability, tests). |
| **kotlinx.serialization** | One Jackson contract is simpler across Java and Kotlin services. |
| **Konsist for the architecture rules** | Kotlin-only. ArchUnit already enforces ADR 3 in every service and reads Kotlin bytecode. |
| **A Gradle version catalog** | The project keeps build conventions and versions in `buildSrc`; one place is enough. |
| **Arrow (`Either`, `Raise`)** | A learning curve for reviewers; sealed results cover the need. |

## Consequences

Positive:

- The correctness rules (idempotency, one booking per transfer, recovery, outbox) are explicit in the SQL and testable.
- The code shows the Kotlin features that matter on the backend: value classes, sealed hierarchies, null safety, exhaustive `when`.
- Build, Docker image, security, errors, architecture tests and layout stay the same as in the Java services.

Negative:

- jOOQ code generation adds a step after every migration: regenerate and commit. CI catches a forgotten one, and generated code shows up
  in diffs.
- `persistence-rules.md` and `test-rules.md` gain Kotlin and jOOQ variants beside the Java and JPA ones.
- Coroutines are not shown. If needed, they can appear later in a non-critical component.
- The polling outbox relay adds some latency (about 100–500 ms) compared with change data capture.

## Follow-ups

- [x] A Kotlin convention plugin in `backend/buildSrc` (Kotlin, `plugin.spring`, jOOQ, detekt, ktlint, Kover), and
      `transfers-service` moved to it. Its Java skeleton is Kotlin, `HexagonalArchitectureTests` included (2026-12-28).
- [x] jOOQ code generation and its check, with the first migration of `transfers-service` (2026-12-28), see "jOOQ code generation" above.
- [x] How long a customer waits for the ledger. The gateway gives a service 2 seconds (`api-gateway`, `read-timeout`), but one call to the
      ledger may take 2 seconds, and it is retried. A transfer makes three calls one after the other (two accounts and the booking), and
      the first one in a currency a fourth, for the fee accounts. Anna would then get the gateway's error and not "PENDING". Decided on
      2026-12-29 (`send-transfer.md` Q16), to be built with Rule 6: one deadline of 1.5 seconds for all calls to the ledger within a
      customer's request, and no retries within it; those are left to the recovery job.
- [ ] detekt 2.0 stable instead of the alpha, once it is released.
- [x] How `transfers-service` learns the fee sub-account ids in `ledger-service`: from `GET /internal/accounts?kind=FEE&currency=EUR`, on
      the first transfer in a currency, and then it keeps them in memory (`LedgerHttpClient`, 2026-12-29). Not at start-up, as first
      proposed, because the service must start while the ledger is down. A failed look-up is not kept: that transfer gets 503
      (`send-transfer.md` Q13) and the next one asks again. A new fee account is used after a restart.
- [x] The property test for "at most one transfer and one booking per key", with `send-transfer.md` Rule 5 (`SendTransferPropertyTest`,
      2026-12-29). It plays sequences of requests one after the other against the real key store; requests at the same moment are left
      to `SendTransferIT`.
- [ ] Event schemas in `events-contract` with the events story.

## References

- Kotlin 2.4: https://kotlinlang.org/docs/whatsnew24.html
- Kotlin support in Spring Boot 4: https://spring.io/blog/2025/12/18/next-level-kotlin-support-in-spring-boot-4/
- Spring Boot 4.0 release notes: https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Release-Notes
- Spring Boot 4.1 (jOOQ 3.20, Kotlin 2.3): https://infoq.com/news/2026/06/spring-boot-4-1
- Exposed 1.0: https://blog.jetbrains.com/kotlin/2026/01/exposed-1-0-is-now-available/
