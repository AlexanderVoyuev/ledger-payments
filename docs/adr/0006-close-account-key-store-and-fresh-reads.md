# 6. Closing an account shares the key store with opening, and reads after a lock are fresh

- Status: accepted
- Date: 2026-12-20

## Context

`close-account.md` Rule 5: an account is closed at most once per request key and customer. A retry with the same key
gets the first answer again, marked as a repeat; any other request to close a closed account is refused as
`ACCOUNT_CLOSED`. Q7: a key belongs to one intended action, whatever kind it is, so a key that opened an account cannot
close one, and a key that closed one cannot open one.

Opening already has a key store, `account_request`, with primary key `(customer_id, idempotency_key)` (ADR 4, ADR 5).
Two requests with the same key at the same moment meet at that key: the second one waits until the first one commits,
and then learns that the key is taken.

Closing reads the account before it takes any lock, because it needs the account's currency to know which accounts to
lock. The first version used JPA for that read. When a request with another key closed the account in the meantime, the
second request still saw it open after its locks, and closed it a second time with a new `closedAt`.

Two decisions follow: where the closing keys live, and how a read after a lock sees what another transaction committed.

## Options

Where the closing keys live:

1. **One store with a kind**: `account_request` gets a `kind` column, `OPEN` or `CLOSE`. The primary key stays
   `(customer_id, idempotency_key)`, so one key can never serve both actions, and the database decides it, also for two
   requests at the same moment.
2. **A separate `close_request` table**: each kind of request keeps its own columns, and `currency` would mean only
   "the currency asked for". But Q7 then needs a check across both tables in the service. Two transactions with the same
   key, one opening and one closing, can both pass that check before either commits, because each inserts into a
   different table and nothing makes them wait for each other.

How a read after a lock sees committed state:

- **F1: detach after mapping**: `AccountPersistenceAdapter.findById` detaches the entity once it has built the domain
  `Account`. A later query in the same transaction finds no copy to reuse and reads the row again.
- **F2: refresh every locked entity**: one more SELECT per account, on every close and later on every booking.
- **F3: read plain values first**: read only the owner and currency before the lock, as values, never as an entity.
  Correct, but it changes the outbound port and the service for one caller, and it leaves the trap in place for the
  next one.

## Decision

Option 1 with F1.

- `AccountRequest` has a `kind` (`OPEN` or `CLOSE`). For a closing request, `currency` is the closed account's
  currency, so the column stays `NOT NULL`. `answerRepeat` (opening) answers only an `OPEN` request in the same
  currency; `answerCloseRepeat` answers only a `CLOSE` request for the same account. Everything else is refused as
  `IDEMPOTENCY_KEY_REUSED`.
- The migration gives existing rows `OPEN`, since every earlier request opened an account, and then drops the column
  default, so new code must always say the kind. `CHECK (kind IN ('OPEN', 'CLOSE'))` is the last line of defence.
- A key forgotten after 24 hours is replaced in the same statement as before; the kind is replaced with it.
- `CloseAccountService` looks the key up first. If it is not remembered, it reads the account, saves the `CLOSE`
  request, takes the advisory lock (ADR 4), locks the customer's open accounts in the currency in id order, and closes.
  The order of waits stays the same as for opening: the key first, then the lock. When the save finds the key taken,
  the request closes nothing and is answered as the repeat of the request that saved it. A refusal rolls back, and the
  rollback forgets the key.
- The adapter detaches what it maps in `findById`. `persistence-rules.md` records this as a rule for every adapter.

## Consequences

- One primary key decides every key collision, whatever the kinds involved. No check across tables, and no race
  between them.
- `currency` now means "the account's currency" for both kinds, not "the currency asked for". For opening the two are
  the same value.
- A retry of a close costs one more SELECT, as a retry of an open does (ADR 5).
- A detached entity is never written back by accident: `save` merges a new entity built from the domain `Account`, so
  nothing changes for writes. A caller that wants a managed entity must load it again, under its lock.
- Bookings will read accounts before they lock them, as closing does. F1 makes those reads safe without extra queries.
- Measured:
  - Without F1, the acceptance example "K1 and K2 for A1 at the same moment" failed 4 runs out of 4, both requests
    answered 200. The persistence test that commits a close between a read and a lock got `Open[]` back. With F1, both
    passed, the example 4 runs out of 4.
  - With the kind check removed from `answerRepeat`, the acceptance example "Anna closed A1 with K1, then sends K1 to
    open a EUR account" failed: the opening was answered as a repeat, carrying the closed A1. With the check it passes.
  - With the save's answer ignored, the same-moment retry was answered 422 `ACCOUNT_CLOSED`. Answering it as the repeat,
    it passed 5 runs out of 5.
