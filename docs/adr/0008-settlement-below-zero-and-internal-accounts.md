# 8. SETTLEMENT may go below zero, and the bank's own accounts have no owner

- Status: accepted
- Date: 2026-12-21

## Context

`book-journal-entry.md` Rule 7 (Q12): a bank officer puts the first money into a customer account as an ordinary
entry from SETTLEMENT, for example SETTLEMENT −100.00 EUR, Anna +100.00 EUR. All balances together always sum to zero,
so SETTLEMENT, the bank's link to the outside world, ends at −100.00 EUR. That is not an overdraft: it records the
100.00 EUR that came in from outside and backs what the bank owes Anna (Rule 3).

The database's last line of defence, `account_no_overdraft CHECK (balance_minor >= 0)`, applied to every account and
would refuse that entry. CLAUDE.md says the database's safeguards are never removed or weakened, and that CUSTOMER and
FEE accounts never go below zero while SETTLEMENT, FX and SUSPENSE may.

Q5 adds a kind to every account and has a migration create one SETTLEMENT and 8 FEE accounts per currency. They belong
to the bank, but `owner_id` was `NOT NULL`, and the domain `Account` requires an owner.

## Options

The safeguard against a balance below zero:

1. **Scope it to CUSTOMER and FEE accounts** (Q6): `CHECK (kind NOT IN ('CUSTOMER', 'FEE') OR balance_minor >= 0)`.
   Just as strict for the accounts the domain rule protects; no check for SETTLEMENT, FX and SUSPENSE.
2. **A large opening balance for SETTLEMENT**, so it never goes below zero. Rejected: no postings would explain that
   balance, and all balances would no longer sum to zero.
3. **Keep SETTLEMENT outside the accounts.** Rejected: funding would no longer be an ordinary entry, and the zero-sum
   trigger would have to allow an exception.

The owner of the bank's own accounts:

- **O1: no owner**, `owner_id` nullable with `CHECK ((kind = 'CUSTOMER') = (owner_id IS NOT NULL))`.
- **O2: a fixed "bank" owner id**, such as the all-zero UUID. No change to `owner_id`, but a token whose customer id is
  that UUID could read the bank's accounts unless every customer read also filters on the kind.

## Decision

Option 1 with O1.

- The migration replaces `account_no_overdraft` with the scoped check in the same statement order: drop, then add, so
  no committed state ever lacks it.
- `kind` is `CHECK`ed against the five kinds. It defaults to `CUSTOMER`, the only kind a customer can open.
- The bank's accounts are created by the migration with `gen_random_uuid()`. Callers find them by kind and currency;
  their ids are not fixed.

## Consequences

- Funding is an ordinary, balanced entry, and the zero-sum trigger needs no exception.
- A bug that takes SETTLEMENT, FX or SUSPENSE far below zero is no longer stopped by the database. The balance check for
  those kinds is the service's job. The invariant check after every suite, planned in `test-rules.md`, is to prove that
  balances equal the sum of their postings.
- No customer id can ever own a bank account. The domain `Account`, which requires an owner, is a customer's account:
  `AccountRepository.findById` loads CUSTOMER accounts only, so a customer asking for a bank account's id gets
  "account not found", not a server error.
- Tested: `JournalPersistenceAdapterTest.storesASettlementBalanceBelowZero` stores SETTLEMENT at −100.00 EUR. It failed
  before this migration, which adds the kind and the SETTLEMENT account it needs, and passes after it.
