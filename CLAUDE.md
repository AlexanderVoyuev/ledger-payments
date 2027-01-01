# CLAUDE.md

## Project context

`ledger-payments` is a small core-banking backend: a double-entry ledger with a payments API, split into microservices, with a thin React UI.
It is a portfolio project, so correctness under concurrency, safe retries and clear decisions matter more than the number of features.

The guiding rule: **money moves inside one service**. Every booking is one local ACID transaction in `ledger-service`.

Work follows a spec-first flow:

1. **Discovery.** A user story goes through Example Mapping (rules, examples, counter-examples, questions). The result is saved as
   `docs/specs/<feature>.md`.
2. **Acceptance tests** come from the spec's rules and examples.
3. **Implementation** comes last.

Treat `docs/specs/*.md` as the source of truth for business behaviour. When code and spec disagree, point it out instead of quietly picking
one. When this file and the build files disagree on a version, task or module name, the build files win: say so and fix this file.

### Where the rules live

This file holds what every task needs. Layer detail is in `.claude/rules/`, loaded when you work with matching files. Read the file yourself
before you create the first class in a layer.

| File | Covers |
|---|---|
| `domain-rules.md` | `Money`, sealed states, invariants in plain Java |
| `integration-rules.md` | Use cases, calls to `ledger-service`, recovery job, outbox and Kafka |
| `persistence-rules.md` | JPA and `JdbcClient`, booking locks, Flyway, database safeguards |
| `web-rules.md` | Controllers, API contract, status and error codes, scopes, OpenAPI |
| `test-rules.md` | Kinds of test, conventions, proofs, Spring Boot 4 test packages |
| `frontend-rules.md` | React client |

## Commands

Monorepo: `backend/` is one Gradle build with one project per service and `events-contract`, `frontend/` is an npm project. Gradle
wrapper, Kotlin DSL, Java 25 toolchain, Spring Boot 4.2. Docker must be running, because tests use Testcontainers.

From `backend/`:

```bash
./gradlew check                                  # ALL tests of all services
./gradlew build                                  # all tests + jars
./gradlew :ledger-service:check                  # all tests of one service
./gradlew :ledger-service:test --tests '*MoneyTest'                        # one class
./gradlew :ledger-service:test --tests '*MoneyTest.someMethod'             # one method
./gradlew :ledger-service:test --tests '*BookJournalEntryIT'               # one acceptance class
./gradlew :ledger-service:test --tests '*HexagonalArchitectureTests'       # layer check only, no Docker needed
./gradlew :transfers-service:updateJooq          # after changing a migration of transfers-service: regenerate, then commit
./gradlew :ledger-service:bootRun                # start one service (first: docker compose up -d postgres kafka keycloak, in the root)
./gradlew :ledger-service:bootTestRun            # the same, with its database from Testcontainers
```

From the root, `docker compose up --build` starts the whole backend. Only the gateway (:8080), and Postgres (:5432), Kafka (:9092) and
Keycloak (:8180) on loopback, are published to the host. Keycloak's setup is `backend/keycloak/ledger-payments-realm.json`, and its pages
differ from Keycloak's own only by `backend/keycloak/themes`. Their data is kept in volumes until `docker compose down -v`, which a change
to the setup file or to `backend/postgres/init.sql` needs.

From `frontend/`: `npm run dev` (:5173, proxies `/api` to the gateway), `npm test -- --run`, `npm run build` (type check and production
build), `npm run format` (Prettier).

Each folder has its own CI workflow (`.github/workflows/backend.yml`, `frontend.yml`), triggered only by changes in that folder.

"Run ALL tests" means `./gradlew check`. Acceptance tests (`*IT`) run in the same `test` task as the rest. Planned: a separate
`integrationTest` task that runs them after `test`; update this section and `/accept` when the build has it.

## Services

| Service | Owns | Database | Kafka | When |
|---|---|---|---|---|
| `ledger-service` | Accounts, journal, postings, balances | `ledger_db` | publishes `ledger.entries` | MVP, week 1 |
| `api-gateway` | Routing, JWT validation, rate limits, request ids | none | none | MVP, week 2 |
| `transfers-service` | Transfer requests, idempotency keys, transfer state | `transfers_db` | publishes `transfers.events` | MVP, week 2 |
| `payouts-service`, `fx-service`, `bank-simulator` | Payout saga, EUR/USD quotes, fake bank | one each; simulator in memory | | Phase 2 |
| `reconciliation-service`, `aml-service` | camt.053 matching, AML rules | one each | | Phase 3 |

- **Do not start Phase 2 or 3 work before the MVP is done.** This includes holds, FX, payouts, reconciliation, AML, Kubernetes and Terraform.
- Do not split accounts from the journal, and do not create a fees service. Either one turns a booking into a distributed transaction.
- `ledger-service` is the only service that writes money, and it calls no other service.
- No service reads another service's database. Ids of another service's entities are stored without foreign keys.
- Services share **contracts only**: JSON Schemas in the versioned `events-contract` module and clients generated from OpenAPI. Never share
  domain classes such as `Money`; each service has its own. `backend/buildSrc` shares build conventions, not runtime code.
- The gateway (:8080) routes `/api/v1/accounts/**` to `ledger-service` (:8081) and `/api/v1/transfers/**` to `transfers-service` (:8082). It
  never routes `/internal/**`.
- Discovery and config are Compose DNS and environment variables. No Eureka, no Config Server.
- A new service needs a project in `backend/settings.gradle.kts`, a database and role in `backend/postgres/init.sql`, an entry in
  `compose.yaml`, a gateway route with a test in `GatewayRoutesTests` if it is public, and a row in the CI matrix.

## Architecture: Hexagonal (Ports & Adapters), inside each service

Package root: `io.github.alexandervoyuev.ledgerpayments.<ledger|transfers|gateway>`. `api-gateway` is configuration only and has no hexagon.

```
domain/model/            records, value objects, sealed states, domain exceptions
domain/service/          business rules, plain classes (not Spring beans)
application/port/in/     use-case interfaces
application/port/out/    interfaces for everything outside (repository, ledger client, event publisher)
application/service/     @Service + @Transactional, orchestration only
adapter/in/web/          @RestController, DTO records
adapter/in/messaging/    Kafka consumers
adapter/in/scheduling/   recovery job
adapter/out/persistence/ JPA entities and repositories, JdbcClient SQL
adapter/out/messaging/   outbox writer and relay
adapter/out/ledger/      HTTP client for ledger-service (transfers-service only)
```

- Dependencies flow inward: adapter → application → domain.
- Domain uses only the JDK (and the Kotlin standard library in `transfers-service`). Application adds only `@Service` and `@Transactional`.
- Controllers NEVER contain logic. Inbound adapters call inbound ports only; outbound adapters implement outbound ports only.
  The exception is upkeep that only watches or cleans what an outbound adapter stores, such as `OutboxAlert`,
  `UnfinishedTransferAlert` and `UnfinishedReversalAlert`: it lives beside that adapter with its own timer, and decides nothing about money.
- `HexagonalArchitectureTests` (ArchUnit) enforces these dependency rules in `ledger-service` and `transfers-service` (ADR 3).
- Constructor injection only (no field `@Autowired`).

### Java 25 and Kotlin

Java and Kotlin only. `transfers-service` is Kotlin (ADR 7); every other service, the bank simulator included, is Java. Both run on the
Java 25 toolchain.

- Java: records for value objects, sealed interfaces for states and results, pattern matching in `switch` without a `default` branch, so a
  new state fails at compile time. No Lombok.
- Kotlin: `data class` and `@JvmInline value class` for value objects, sealed interfaces for states and results, `when` over them without
  an `else` branch, for the same reason. Expected business failures are sealed results, not exceptions. No Arrow.

## Domain rules to keep in mind

### Money and ledger

1. Postings in a journal entry sum to zero per currency. An entry has two or more postings.
2. Journal entries and postings are append-only. A correction is a reversal: a new mirror entry. Never UPDATE or DELETE them.
3. A customer account's available balance (ledger balance minus active holds) never drops below zero.
4. An account holds exactly one currency. MVP transfers are same-currency only.
5. Amounts are `long` minor units in a `Money` record with the ISO 4217 exponent (2 for EUR, 0 for JPY). Use `Math.addExact`. **Never use
   `double`, and never use `BigDecimal` for amounts.** `BigDecimal` is only for FX rates, rounded `HALF_EVEN` once, at conversion.
6. One idempotency key per client creates at most one transfer.
7. One transfer creates at most one booking, whichever service retries.

Example: A sends 50.00 EUR to B with a 0.50 EUR fee. One entry, three postings: A −5050, B +5000, FEE +50.

- Account kinds: CUSTOMER, FEE, SETTLEMENT, FX, SUSPENSE. CUSTOMER and FEE can never go negative.
- A booking locks its accounts **in sorted account-id order**, checks the balance, and writes everything in one transaction.
- The fee is flat (0.50 EUR), set by the server and booked as a third posting to one of N fee sub-accounts chosen by hash.
- An account closes only at zero balance.
- A transfer debits at most 1,000,000.00 in its currency, fee included (`send-transfer.md` Q12). `ledger-service` refuses any posting
  above 1,000,000,000.00, so no sum or balance can overflow a `long` (`book-journal-entry.md` Q14).
- The database is the last line of defence. Never remove or weaken its safeguards (`persistence-rules.md`).

### Transfers

- States: REQUESTED → COMPLETED, REJECTED or PENDING; PENDING → COMPLETED or REJECTED; COMPLETED → REVERSED.
- Every public POST needs an `Idempotency-Key` header. A repeat returns the first response, or, for a transfer, its current
  state (`send-transfer.md` Q9); the same key with another body is refused.
- A rejected transfer is stored as REJECTED and nothing is booked.
- **A timeout from `ledger-service` is not a failure**, because the booking may have happened. Answer 202 PENDING; the recovery job retries
  with the same key.

### Between services

- Commands are synchronous REST, facts are Kafka events written through the service's own outbox.
- Every internal call is idempotent: `Idempotency-Key` = the caller's own id (the transfer id).
- Never hold a database transaction open across an HTTP call.

## Development Process

Follow these steps for every feature. Do NOT skip steps.

Step 1: Discovery — Run `/discover`.
Propose rules, surface questions with options, let the user decide.
Save the draft spec to `docs/specs/`.
STOP. User reviews, edits, and annotates the spec.
Do NOT proceed if the spec has unresolved questions.
Re-read the final spec before continuing.

Step 2: Acceptance Test — Run `/accept` for the NEXT rule only.
`@Nested` = rule, test = example. `@SpringBootTest` + MockMvc.
Complete Step 3 until this rule is GREEN before writing the next.

Step 3: TDD (Inner Loop) — Run `/tdd`: RED → GREEN → REFACTOR → CHALLENGE.
Write ONE failing test. Minimum code to pass. Refactor.
Run ALL tests of the service you changed, and of every service if a contract changed. STOP after each cycle.

Step 4: Review — Run `./gradlew check`, then `/review`.
Verify coverage, service boundaries, no AI smells. Update CLAUDE.md or the matching rule file if new conventions emerged. Write an ADR in
`docs/adr/` for a decision with real alternatives: options rejected, reason, and a measurement where possible.

## AI Code Generation Risks

- Worthless tests: tautological assertions, `assertNotNull()` instead of value checks, tests that duplicate implementation logic.
- NEVER modify a test to make it pass. Fix the production code. No `@Disabled`, no loosened assertions, no swallowed exceptions.
- Concurrency bugs hidden by `synchronized`, `Thread.sleep`, or a lower worker count. Fix the locking in the database instead.
- Outdated patterns: `jakarta.*`, not `javax.*`. JUnit Jupiter (`org.junit.jupiter`), never JUnit 4. Jackson 3, Testcontainers 2.
- Verbose Java: records over POJOs, pattern matching over if/else.
- Over-engineering: no interfaces with one implementation (except hex ports).
- Complex workarounds: if a fix feels complex, stop and ask.

## Design docs

- Architecture, service contracts and delivery plan: Claude Docs, "Microservices Discovery" (https://claude.ai/artifact/NztumXY6jc7tqZJNauxajX).
- Entities, REST conventions and error codes: Claude Docs, "Discovery", tab "Modulith design"
  (https://claude.ai/artifact/VMiJxLn4sGZBNGMsKYa9eg). Its module structure is superseded; where the two differ, Microservices Discovery wins.
- UI mockups: https://claude.ai/artifact/BVYhvzwoawfaczHDSnmsDU
- Architecture decisions: numbered ADRs in `docs/adr/`.

## Status (2026-12-31)

`docs/specs/open-account.md` is agreed: rules 1 to 8 are implemented (Rule 8, added 2026-12-28 for `send-transfer.md`, shows a customer's
account to a trusted service at `/internal/customer-accounts/{id}`; the rule 2 checks that needed bookings are tested with
`book-journal-entry.md` and `posting-history.md`), its notes from other specs included; the permission checks are tested in `SignInIT`.
`docs/specs/close-account.md` is agreed (2026-12-20); rules 1 to 7 are implemented; the reversal example of its rule 3 is tested in
`reverse-journal-entry.md` Rule 4.
Opening and closing share one key store, `account_request`, with a `kind`. `docs/specs/book-journal-entry.md` is agreed (2026-12-21); Rules
1 to 7 are implemented (Rule 2 with its closed-account counter-example; Rule 3 refuses a FEE account below zero too, and its example, a
reversal that debits FEE, is tested in `reverse-journal-entry.md` Rule 1; Rule 5 claims the caller's request id before it locks, ADR 9;
Rule 6 refuses a sign-in with both scopes, Q17; Rule 7 with Q21's kind per booker). Q14 to Q18 were added the same day, Q19 to Q21 on
2026-12-22. Its
tests also cover a booking to a closed account (`close-account.md` rule 3, tested in Rules 2 and 7) and the counter-example of
`open-account.md` rule 2, whose "no postings" check moved to the posting history story; the rest of `close-account.md` rules 1 and 3 is
tested in `CloseAccountIT`.
`docs/specs/posting-history.md` is agreed (2026-12-22), with Q1 to Q10; Rules 1 to 4 are implemented. Its Rule 1 carries
the "no postings" check of `open-account.md` rule 2, and orders lines by the order they changed the balance, not by booking time (Q1).
Its Rule 2 shows the transfer id as the caller sent it, as text (Q10).
`docs/specs/reverse-journal-entry.md` is agreed (2026-12-23), with Q1 to Q11; Rules 1 to 7 are implemented. Its Q1 changes Q1 of
`book-journal-entry.md` for reversals: the caller names the transfer, and the ledger builds the mirror.
`docs/specs/publish-journal-entries.md` is agreed (2026-12-25), with Q1 to Q16; Rules 1 to 7 are implemented (Rule 3 with
one relay at a time, ADR 11).
`docs/specs/send-transfer.md` is agreed (2026-12-21), for `transfers-service` in Kotlin (ADR 7); Q12 (at most 1,000,000.00 per transfer, fee
included) was added the same day, Q13 (the key is looked up before the ledger is asked), Q14 (an account that is not found is 422) and Q15
(no amount with a decimal point) on 2026-12-28; on 2026-12-29, Q7 changed (no fee when a transfer sends all of a balance of exactly 0.50
too), Q13 was extended to the ledger's fee accounts, and Q16 (one deadline of 1.5 seconds for all calls to the ledger), Q17 (a retry waits
for a first request that is still being booked) and Q18 (looking up a rejected transfer shows why) were added. Rules 1 to 7 are implemented
(`SendTransferIT`, and `SendTransferPropertyTest` for Rule 5), with WireMock in place of `ledger-service` and Keycloak; the recovery job has
no circuit breaker yet. `SignInIT` runs it with the real Keycloak.
`docs/specs/reverse-transfer.md` is agreed (2026-12-28), with Q1 to Q13, for `transfers-service`; Rules 1 to 7 are
implemented (`ReverseTransferIT`). Its Q1 lets a bank officer look up a single transfer, its Q6 keeps a transfer COMPLETED while its
reversal, a record of its own, is pending, its Q9 (added 2026-12-30) shows both as they were at one moment, and its Q13 shows the sender the
ledger's booking time of the reversal.
`docs/specs/publish-transfer-events.md` is agreed (2026-12-31), with Q1 to Q9, for `transfers-service`; Rules 1 to 7
are implemented (`PublishTransferEventsIT`). It publishes only outcomes (completed, rejected, reversed), each a type with a schema of its
own (Q6), keyed by the transfer id, and takes over the ledger's decisions about relay, alert and clean-up (Q7). Its Q9 leaves the design
document's demo consumer to a decision after the UI.
`docs/specs/sign-in.md` is agreed (2026-12-26), with Q1 to Q18, for `api-gateway`, Keycloak and the permission checks of `ledger-service`;
Rules 1, 2 and 5 are implemented and tested in `ledger-service` (`SignInIT`), Rules 3, 4, 6 and 7 in both services: each has a `SignInIT`.
`transfers-service` checks its own permissions of Rule 5 (`TransferControllerTest`, `SendTransferIT`); its `SignInIT` tests the
counter-example of Rule 6 with a PENDING transfer and the two examples of Rule 7 about sending. What Rule 5 lets a bank officer do with
transfers is tested in `ReverseTransferIT`.
`docs/specs/ledger-under-load.md` is agreed (2026-12-28), with Q1 to Q5; Rules 1 to 4 are implemented as tests only, because it adds no
behaviour: `LedgerUnderLoadIT` for Rules 1 to 3 and `LedgerPropertyTest` for Rule 4. Step 1 of the build order is complete.
Update this section when a spec or rule changes state.

Not in the build yet; add each with the first code that needs it: Resilience4j, OpenTelemetry and Jaeger, `integrationTest`,
Toxiproxy, contract tests. `ledger_owner` owns `ledger_db` and runs its migrations; `ledger-service`
connects as `ledger_app`, and so do the tests (`TestcontainersConfiguration`). A test that starts the whole service also imports
`KafkaTestcontainersConfiguration`, because the outbox relay runs in it.

Build order:

1. `ledger-service`: accounts (open, read, close) → book a journal entry → posting history → reversal → outbox → concurrency and property tests
2. `transfers-service` and `api-gateway`: transfer → fee → idempotency → timeout and recovery → reversal → events → contract and failure tests
   (reversal before events since 2026-12-30: its spec is agreed, nothing reads `transfers.events` yet, and the events can then cover it)
3. `frontend`: the three screens

A struck rule in a spec (`~~Rule N~~`) keeps its number, so rule numbers never shift.

### Open questions

Do not settle these silently. Raise the question in /discover for the feature that needs it.

1. ~~**Uniqueness of a booking.**~~ Settled in `book-journal-entry.md` (Q9): the key is `(source, source_id, kind)`, so the reversal of a
   transfer reuses the transfer id.
2. ~~**First money.**~~ Settled in `book-journal-entry.md` (Q12, Q13): a bank officer with `ledger:admin` books from SETTLEMENT through the
   internal booking command, only between SETTLEMENT and a customer account.
3. ~~**Who calculates the fee**~~ Settled in `send-transfer.md` (Q5): `transfers-service`. It keeps the fee on the transfer and sends it as
   its own posting in the booking (`book-journal-entry.md` Q1).
4. ~~**Key of `ledger.entries`.**~~ Settled in `publish-journal-entries.md` (Q1): one event per posting, keyed by account id, so each
   account's events keep the order of its balance.
5. HTTP contract tests: Spring Cloud Contract or Pact?

Proposed defaults, to be confirmed in the spec: a reversal that would push the receiver below zero is rejected with `INSUFFICIENT_FUNDS`;
idempotency keys are kept for 24 hours; 8 fee sub-accounts per currency; another customer's account returns 404, not 403. Confirmed for
opening and reading accounts (`open-account.md`) and for closing them (`close-account.md`): 24 hours and 404. Confirmed for sending
transfers (`send-transfer.md` Rule 5): 24 hours. Confirmed for booking (`book-journal-entry.md` Q5): 8 fee sub-accounts per currency, which
the fee story may change. Confirmed for reversals in the ledger (`reverse-journal-entry.md` Q4): `INSUFFICIENT_FUNDS`.
