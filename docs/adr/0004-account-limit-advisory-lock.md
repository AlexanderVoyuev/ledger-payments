# 4. An advisory lock keeps a customer within the account limit

- Status: accepted
- Date: 2026-12-19

## Context

`open-account.md` Rule 6: a customer holds at most 5 open accounts per currency. The spec's example sends two requests
for the last place at the same moment, with different keys, and expects one account to be opened and the other request
to be refused.

Opening reads a count and then inserts a row. Under read committed, both requests count 4 before either commits, and
both insert. The request keys do not help, because the two keys differ. A raised limit per customer is a later story,
so the limit should stay in the domain and not move into the schema.

## Options

1. **Lock the customer's existing accounts** with `SELECT … FOR UPDATE`: does not work. After the first request
   commits, the second one counts its locked rows again, and the new account is not among them. A customer without
   accounts has no row to lock.
2. **Serializable isolation for opening**: PostgreSQL aborts one of the two transactions, and the service needs a
   retry loop that turns a serialization failure into either a new attempt or a refusal.
3. **A count row per customer and currency**, raised with one statement: "add one, only while under 5". The database
   enforces the limit. But the count is a second copy of the number of accounts, which closing an account must keep in
   step, and the 5 moves into SQL, against the later per-customer limit.
4. **An advisory lock per customer and currency for the length of the transaction**, then a count of the real account
   rows.

## Decision

Option 4. `AccountRepository.lockAndCountOpen` runs, in the opening transaction:

```sql
SELECT pg_advisory_xact_lock(hashtextextended('account-limit:<customer id>:<currency>', 0));
```

and then counts the customer's accounts in the currency. The second of two requests waits until the first one commits
or rolls back. Under read committed its count is a new statement with a new snapshot, so it sees the account the
first one opened. The domain (`AccountLimit`) decides on the count.

- The lock and the count are one port method, so the count cannot be read without the lock.
- The service saves the request key first and takes the lock second, on every path. A retry with the same key waits
  on the key and never reaches the lock, so the two waits cannot form a cycle.
- A refusal is an exception: the transaction rolls back, the lock is released and the key is not used up.

## Consequences

- No schema change, and no second copy of the count: it always comes from the account rows.
- The database does not enforce the limit. Every future way of opening an account must go through
  `lockAndCountOpen`.
- Requests from one customer in one currency open their accounts one at a time. A hash collision between two
  customers makes their requests wait for each other, with correct answers.
- The lock means nothing outside a transaction: it is released at once in autocommit.
- Measured: with the limit check but without the lock, the same-moment acceptance test failed in both runs, with both
  requests answered 201. With the lock, the Rule 6 tests passed 5 runs out of 5.

## Later changes

- 2026-12-20 (`close-account.md`, ADR 6): closing takes the same advisory lock before it locks the customer's open
  accounts in the currency, so opening and closing in one currency are served one at a time. The lock's name still says
  `account-limit`; renaming it would split the lock while old and new code run side by side. The count leaves closed
  accounts out (`close-account.md` Rule 7).
