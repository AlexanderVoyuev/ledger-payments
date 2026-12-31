---
paths:
  - "backend/*/src/test/java/**"
  - "backend/*/src/test/kotlin/**"
---

# Backend tests

Tests are executable specifications. NEVER modify a test to make it pass: fix the production code. No `@Disabled`, no loosened assertions, no
swallowed exceptions.

`transfers-service` is Kotlin (ADR 7). The same kinds, conventions and proofs apply, with these equivalents: Kotest assertions for AssertJ,
Kotest property tests for the seeded random sequences, `@MockkBean` (springmockk) for `@MockitoBean`, a KDoc for the class Javadoc, and
repository tests on jOOQ against Testcontainers PostgreSQL instead of `@DataJpaTest`.

## Kinds of test

Acceptance tests (`*IT`) live in `<service root package>/acceptance/`. Unit and slice tests (`*Test`) live beside their production code.

- **Domain:** plain JUnit + AssertJ, NO Spring. Property tests: any random sequence of transfers, fees and reversals keeps the ledger
  invariants (`LedgerPropertyTest`). They use `java.util.Random` in plain JUnit, with new seeds on every run, and a failure names its seed.
  Not jqwik: its maintainers do not want it used with AI coding agents since 1.10, and it is built for JUnit Platform 1.
- **Repository:** `@DataJpaTest` + `@Import(<Adapter>.class)` on PostgreSQL. Call `TestEntityManager` `flush()` and `clear()` before reading
  back, so the test really reloads from the database.
- **Web:** `@WebMvcTest(<Controller>.class)` with `@MockitoBean` for the in-ports. Mocks are allowed only here, never in acceptance tests. For
  a rejected request, assert the status, the problem `code` and `verifyNoInteractions(<useCase>)`.
- **Acceptance:** `@SpringBootTest` + MockMvc with Testcontainers (Postgres, Kafka) through `@ServiceConnection`. WireMock stands in for
  another service. Tokens come from `TestTokens`; only sign-in tests run Keycloak (`KeycloakTestcontainersConfiguration`), with the same
  setup file as Docker Compose.
- **Contract:** a breaking change to the transfers-to-ledger API or to an event schema must fail CI.
- **Never use H2.** Locks, the deferred trigger, `SKIP LOCKED` and `REVOKE` only mean something on real PostgreSQL. Connect as the restricted
  app role, not as the owner.

## Conventions

- One acceptance class per spec, named `<Feature>IT`, with a class Javadoc naming the spec file.
- `@DisplayName` copies the spec: "Rule N: <rule text>" on the `@Nested` class, "The one where ..." on each example.
- A spec table becomes `@ParameterizedTest` + `@CsvSource(textBlock = ...)`, with `#` comment rows for groups and boundaries.
- State is set up only through the API. Private HTTP helper methods inside the test class are fine. In sign-in tests, customers use
  Keycloak's own pages, and its admin API is only for what the bank's operator does, such as giving a service a new password. Tests that
  need time to pass move Keycloak's clock (`moveClock`) and set it right afterwards.
- Acceptance tests share one Spring context and database, and nothing rolls back. Every test opens its own accounts and uses its own client id.
- Inline test data per test. No shared fixtures.

## Assertions

- Assert exact minor units as literals: `isEqualTo(5050L)`. Never recalculate the expected value in the test.
- Assert every posting of an entry, not only the sender's. For 50.00 EUR with a 0.50 EUR fee: A −5050, B +5000, FEE +50.
- No tautologies, and no `isNotNull()` where a value can be checked.

## Proofs

These must stay green and must not be scaled down. Never hide a concurrency bug with `synchronized`, `Thread.sleep` or fewer workers.

| Proof | What it checks |
|---|---|
| Invariant check, after every suite | Every entry sums to zero per currency; every cached balance equals the sum of its postings. `LedgerInvariants`, a JUnit extension (`@ExtendWith`) on every test class that commits, since each test context has its own database |
| Concurrency test | 200 workers, 10 accounts, 10,000 transfers: exact balances, no deadlocks, none negative (`LedgerUnderLoadIT`, with a database of its own) |
| Parallel duplicates | 20 identical requests at once create exactly one transfer, or exactly one reversal; in the ledger, exactly one entry (`SendTransferIT`, `ReverseTransferIT`, `LedgerUnderLoadIT`) |
| Failure injection (Toxiproxy) | Timeouts and retries between the two services cause 0 double bookings |

## Spring Boot 4 test packages

- `org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest`
- `org.springframework.boot.jpa.test.autoconfigure.TestEntityManager`
- `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest` and `.AutoConfigureMockMvc`
- `org.springframework.test.context.bean.override.mockito.MockitoBean`
- `org.testcontainers.postgresql.PostgreSQLContainer`, `org.testcontainers.kafka.KafkaContainer`
- JSON: `tools.jackson.databind.json.JsonMapper` and `tools.jackson.databind.JsonNode` (not `com.fasterxml`)
