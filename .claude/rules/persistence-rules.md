---
paths:
  - "backend/*/src/main/java/**/adapter/out/persistence/**"
  - "backend/*/src/main/resources/db/migration/**"
  - "backend/postgres/**"
---

# Persistence adapter and migrations

## Adapter

- Implements outbound ports only. JPA entities, Spring Data repositories and adapters are package-private and map to and from domain records.
- Accounts and transfers use JPA. Bookings use `JdbcClient` with explicit SQL (locks, batch inserts).
- A JPA entity never writes a balance column.
- A booking is one transaction, in this order: lock the accounts with `SELECT … FOR UPDATE` **in sorted account-id order**, check the balance,
  write the entry, the postings (with `balance_after_minor`), the cached balances and the outbox row.
- Never UPDATE or DELETE `journal_entry` or `posting`.
- Amount columns are `bigint` minor units, named `*_minor`, next to a currency column.
- Lists use a cursor (keyset) query, never `OFFSET`.
- Ids of another service's entities are stored without foreign keys. Never connect to another service's database.

## Migrations

- The schema comes only from Flyway; Hibernate runs with `ddl-auto: validate`.
- Files live in the service's `src/main/resources/db/migration/`, named `V<yyyyMMddHHmm>__<what>.sql`. Never edit a migration that is on `main`.
- The database is the last line of defence. Never remove or weaken: the deferred zero-sum trigger, `REVOKE UPDATE, DELETE` on `journal_entry`
  and `posting`, the overdraft `CHECK`, the unique source id on `journal_entry`.

Tests: `@DataJpaTest` on PostgreSQL through Testcontainers, never H2. See `test-rules.md`.
