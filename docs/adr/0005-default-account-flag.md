# 5. A flag on the account marks a customer's default account in a currency

- Status: accepted
- Date: 2026-12-19

## Context

`open-account.md` Rule 7: a customer's first account in a currency becomes their default for that currency, where
money sent to them by name or email will arrive. Opening a second account in the currency leaves the first one as the
default. The default is chosen automatically (Q10), and the account shows it as `isDefault` in the response to opening
it and to reading it.

Three later stories will use the fact: transfers to a default account, changing the default account, and closing an
account. Two things must hold:

- At most one default per customer and currency, also when two requests for a first account arrive at the same moment.
- A retry with the same `Idempotency-Key` gets the first response again (Rule 5), `isDefault` included. That answer is
  rebuilt from the key store (`account_request`), which is saved before the limit count (ADR 4). When the key is saved,
  nobody knows yet whether the account will be the first in its currency.

## Options

Where the fact lives:

1. **A flag on the account**: `account.is_default`, guarded by a partial unique index on `(owner_id, currency) WHERE
   is_default`. `Account` gets an `isDefault` component.
2. **A `default_account` table** with primary key `(owner_id, currency)` and the default's `account_id`. The primary
   key gives one default per currency, and changing the default would be one UPDATE. But `Account` cannot answer
   `isDefault` on its own: reading an account and answering a retry each need a second lookup, and the fact sits apart
   from the row it describes.
3. **Derive it**: the earliest account in the currency is the default. Nothing to store, but the table has no opening
   time, and a default the customer can change later has to be stored anyway.

How a retry learns the flag:

- **R1: read the stored account** by the id the key store holds, and take its flag.
- **R2: copy the flag into `account_request`**, with an UPDATE after the count in the same transaction. A retry then
  needs only the key store, but the key store keeps a second copy of an account fact, and every open needs one more
  write.

## Decision

Option 1 with R1.

- The domain decides: `Account.open(id, ownerId, currency, openInCurrency)` makes the account the default when
  `openInCurrency == 0`. The count is the one `lockAndCountOpen` returns under the advisory lock (ADR 4), so two
  requests for a first account in one currency are served one at a time, and the second one counts 1.
- The service creates the account id before it saves the key, and builds the account after the count. The order of
  waits stays the same as in ADR 4: the key first, then the lock.
- `is_default` has no column default after the migration, so every insert must say whether the account is the default.
  The partial unique index is the last line of defence: a second default in a currency fails at the database instead
  of being stored.
- A retry reads the account through `AccountRepository.findById` and `AccountRequest.answerRepeat` copies its flag. A
  saved key always has its account, because both commit in one transaction and the key's foreign key to the account is
  checked at commit.
- Existing accounts are filled in by the migration: one default per customer and currency they already hold, the one
  with the lowest id. The account opened first cannot be known, so the lowest id is a stable choice, not a meaningful
  one.

## Consequences

- One source of truth for the default, next to the account it describes. Reading an account needs no second lookup.
- A retry costs one more SELECT. A retry with a key already used for another currency also reads the account before it
  is refused.
- A retry answers with the account's current flag, not the one it had when it was opened. The two only differ once the
  change-default story exists; that story must decide whether a retry may show a changed default. It must also make
  `is_default` updatable (the JPA entity writes it on insert only) and clear the old default before setting the new
  one in the same transaction, because the index is not deferrable.
- The index does not look at the account's status. The close-account story must decide what happens to a closed
  default, and whether "first account in a currency" means the first ever or the first open one. Otherwise a closed
  default blocks a new one at the index.
- Every future way of opening an account must pass the count from `lockAndCountOpen` to `Account.open`, as ADR 4
  already requires for the limit.
- Measured: with the partial unique index removed, `AccountPersistenceAdapterTest`'s test for a second default failed;
  with it, it passed. The Rule 5 and Rule 6 acceptance tests compare the whole first response with the retry's, and
  they pass with `isDefault` in the body. The backfill was run on a throwaway PostgreSQL 18 with two customers and four
  accounts: each customer and currency got exactly one default, and the index was created afterwards without error.

## Later changes

- 2026-12-20 (`close-account.md` Rule 6): settles the consequence on closed defaults. "First account in a currency"
  means the first open one. Closing clears the flag, and the open account in the currency opened earliest becomes the
  default, ties ordered by account id. `is_default` is now updatable, and the closed account is written before its
  successor, each at once, because the index is not deferrable. Accounts store their opening time for this
  (`opened_at`).
