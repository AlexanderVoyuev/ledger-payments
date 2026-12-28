---
paths:
  - "backend/*/src/main/java/**/domain/**"
  - "backend/*/src/main/kotlin/**/domain/**"
---

# Domain layer

Plain Java, or plain Kotlin in `transfers-service` (ADR 7): the domain depends only on itself, the JDK and, in Kotlin, the Kotlin standard
library. `HexagonalArchitectureTests` fails the build otherwise, so no Spring, `jakarta.*`, Kafka, Jackson, jOOQ or logging imports. In
Kotlin, records become `data class` or `@JvmInline value class`, and `switch` becomes `when` without `else`.

- `domain/model/`: records, value objects, sealed states, domain exceptions. `domain/service/`: business rules in plain classes, not beans.
- Amounts are `long` minor units in this service's own `Money` record. Add with `Math.addExact`. Never `double`, and never `BigDecimal` for
  an amount; `BigDecimal` is for FX rates only (Phase 2).
- `Money` knows its ISO 4217 exponent (2 for EUR, 0 for JPY) and refuses to combine two currencies.
- Validate invariants in the constructor: a `JournalEntry` that does not sum to zero per currency, or has fewer than two postings, cannot exist.
- Journal entries and postings are immutable. A correction is a new mirror entry.
- States and results are sealed interfaces. `switch` over them without `default`, so a new state fails at compile time.
- An outcome that must be stored is a sealed result (`Rejected`), not an exception. Everything else is a domain exception that knows nothing
  about HTTP.
- In `transfers-service`, account ids are opaque: balances and bookings belong to `ledger-service`.

Tests: plain JUnit + AssertJ, no Spring. Property tests with seeded random sequences for the ledger invariants
(`LedgerPropertyTest`).
