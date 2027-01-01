---
paths:
  - "backend/*/src/main/java/**/adapter/out/persistence/**"
  - "backend/*/src/main/kotlin/**/adapter/out/persistence/**"
  - "backend/*/src/main/resources/db/migration/**"
  - "backend/postgres/**"
---

# Persistence adapter and migrations

## Adapter

- Implements outbound ports only. JPA entities, Spring Data repositories and adapters are package-private and map to and from domain records.
- In `ledger-service`, accounts use JPA and bookings use `JdbcClient` with explicit SQL (locks, batch inserts).
- `transfers-service` uses jOOQ with Kotlin code generated from the Flyway schema, and no JPA (ADR 7). The generated code is committed in
  `src/generated/kotlin`: never edit it. After a migration changes, run `./gradlew :transfers-service:updateJooq`; `check` fails if it is
  out of date. Locks and conflicts are explicit in the SQL: `INSERT … ON CONFLICT DO UPDATE … WHERE` the old key is forgotten for keys,
  `FOR UPDATE SKIP LOCKED` for the recovery job, and a session advisory lock for the outbox relay, never `SKIP LOCKED` (ADR 11).
- A JPA entity never writes a balance column.
- A booking is one transaction, in this order: claim the caller's request id with `INSERT INTO journal_entry … ON CONFLICT DO NOTHING`
  (ADR 9), lock the accounts with `SELECT … FOR UPDATE` **in sorted account-id order**, check the balance, write the postings (with
  `balance_after_minor`), the cached balances and the outbox rows, one per posting.
- Sorted account-id order is PostgreSQL's order of the `uuid` type, which is the order of the id's text. Never sort ids with
  `UUID.compareTo`: it compares signed numbers, so two pieces of code could lock in different orders and deadlock.
- A read before a lock must not leave a managed entity behind: an adapter detaches what it maps, so the locked read sees committed state.
  Otherwise JPA answers a later query in the same transaction from its old copy, even after `FOR UPDATE`.
- Never UPDATE or DELETE `journal_entry` or `posting`.
- Order an account's postings by `posting.seq`, never by `journal_entry.booked_at` (ADR 10). `seq` follows the balances only
  because postings are inserted while their booking holds its accounts' locks, and its sequence is never cached above 1:
  keep both.
- Amount columns are `bigint` minor units, named `*_minor`, next to a currency column.
- Lists use a cursor (keyset) query, never `OFFSET`.
- Ids of another service's entities are stored without foreign keys. Never connect to another service's database.

## Migrations

- The schema comes only from Flyway; Hibernate runs with `ddl-auto: validate`.
- Files live in the service's `src/main/resources/db/migration/`, named `V<yyyyMMddHHmm>__<what>.sql`. Never edit a migration that is on `main`.
- The database is the last line of defence. Never remove or weaken: the deferred zero-sum trigger, `REVOKE UPDATE, DELETE` on `journal_entry`
  and `posting`, the overdraft `CHECK` on CUSTOMER and FEE accounts (SETTLEMENT, FX and SUSPENSE may go below zero, as
  `book-journal-entry.md` Q6 decided, ADR 8), the `CHECK` that a closed account holds no money, the `CHECK` that only a closed account has a
  closing time, the foreign key that keeps a posting in its account's currency (`posting_in_account_currency`), the unique source id on
  `journal_entry` (`journal_entry_one_per_request`), the order of postings: `posting.seq` generated always and unique
  (`posting_seq_unique`), with its sequence's cache of 1 (ADR 10), and the same for
  `outbox_event.seq`, whose rows the service may mark as published but never change, the trigger that
  refuses to delete an unpublished event (`outbox_event_only_published_deleted`), and the TCP settings on the database (keepalive and
  `tcp_user_timeout`), which free the locks of a host that disappeared (ADR 11). In `transfers-service`: the primary key of
  `transfer_request` (customer and key), which lets one of two simultaneous requests in, and its deferred foreign key to `transfer`, so no
  key is kept without its transfer (`send-transfer.md` Rule 5); the same two for `transfer_reversal_request` (officer and key) and its
  reversal (`reverse-transfer.md` Rule 5); and the unique index `transfer_reversal_one_at_a_time`, which lets only one
  reversal of a transfer be under way or done (`reverse-transfer.md` Rules 5 and 6), and the `CHECK`s that a reversal has a refusal reason
  exactly when it is REFUSED (its Q5), and a transfer the time of its reversal exactly when it is REVERSED (its Q13). Its `outbox_event.seq`
  is generated always too, with a cache of 1, and keeps the events of one transfer in order (`publish-transfer-events.md` Rule 3), and
  the same trigger refuses to delete an unpublished event (its Rule 6). Its
  database has the same TCP settings (`publish-transfer-events.md` Q7).

Tests: `@DataJpaTest` on PostgreSQL through Testcontainers, never H2. See `test-rules.md`.
