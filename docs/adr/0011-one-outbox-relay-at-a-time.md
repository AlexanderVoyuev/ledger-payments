# 11. A session lock lets one outbox relay publish at a time

- Status: accepted
- Date: 2026-12-25

## Context

`publish-journal-entries.md` Rule 3: each account's events are published in the order its balance changed. The outbox
has that order (`outbox_event.seq`, taken under the account's lock as in ADR 10), and one relay that sends one event at a
time keeps it. Every copy of `ledger-service` runs a relay, though. Q5 decided that only one publishes at a time, and that
another copy takes over if it stops; Q12 gives it one minute, even if the first copy's host disappears. This ADR records how.

## Options

1. **A PostgreSQL advisory lock held by the database session** (`pg_try_advisory_lock`) for one run of the relay. A copy
   that does not get it does nothing until its next run, 200 ms later. PostgreSQL frees the lock when the session ends.
2. **`FOR UPDATE SKIP LOCKED`.** Rejected in the spec (Q5): while one relay holds Anna's first event, the other skips it
   and publishes her second.
3. **An advisory lock held by a transaction**, as in ADR 4. Rejected: the transaction would stay open while Kafka
   answers. The marks would also commit together, so one failure would send up to 500 published events again.
4. **A lease: a row with an owner and an expiry time.** Rejected: a copy that is only slow can outlive its lease and
   publish beside its successor, and there is an expiry time to choose and renew.
5. **A leader chosen outside the database** (Kubernetes, ShedLock). Rejected: another part to run, for something
   PostgreSQL already does.

## Decision

Option 1, in `OutboxRelay`.

- The lock's key is `hashtextextended('outbox-relay:ledger.entries', 0)`, a readable name hashed as in ADR 4.
- The events are read and marked **in the session that holds the lock**. A copy that lost its session cannot mark the
  event it was sending, so its run ends there instead of going on beside its successor.
- The waiting events are read after the lock is taken, so a copy sees every mark of the one before it.
- The lock is released after every run. The connection goes back to the pool, and would otherwise keep it.
- `V202612251400__notice_a_lost_host.sql` sets TCP keepalive on the database: a check after 15 idle seconds, then 3 checks
  5 seconds apart. `V202612251500__notice_a_lost_host_while_answering.sql` adds `tcp_user_timeout`, 30 seconds, because
  keepalive does not run while PostgreSQL waits for a client to acknowledge an answer. Rejected: `SET` in the relay's
  session, which would leave the locks of a lost booking for two hours.

## Consequences

- A copy that stops while it sends an event leaves that event unmarked, and the next copy sends it again with the same id.
  Rule 4 allows that. At most one event per takeover is repeated, because each is marked before the next is sent.
- The relay holds one pooled connection for a whole run, also while it waits for Kafka. It holds no transaction.
- When a copy's process stops, its connection closes and the lock is free at once. When its **host** disappears without
  closing the connection, PostgreSQL closes its session after about 30 seconds: instead of two hours when it was idle, and
  of about 15 minutes when an answer was on its way. The account locks of a booking are freed in the same way.
- A network that fails for more than about 30 seconds closes the sessions of a healthy copy too. Its open bookings roll
  back, and the callers retry them with the same key.
- The lock needs a real session: a connection pooler in transaction mode, such as PgBouncer's, would break it.
- Tested: `OutboxRelayTest.leavesPublishingToOneCopyUntilThatOneStops` ends the first copy's session in the middle of a
  run, and `PublishJournalEntriesIT` Rule 3 runs a second copy of the service as its own process. Without the lock, both
  failed. Rule 3 also cuts a container that holds the lock off its network, once while idle and once
  while it is being answered. Without the migration for each, nobody took over within the minute.

## Later changes

- 2027-01-01: `transfers-service` publishes `transfers.events` in the same way (`publish-transfer-events.md` Q7), with its own key,
  `outbox-relay:transfers.events`, and the same TCP settings (`V202701011235__notice_a_lost_host.sql`). Measured there: another copy takes
  over about 33 seconds after the host disappeared. Without the lock, two copies kept the order of one transfer's events, but a repeat of
  "completed" arrived after "reversed".
