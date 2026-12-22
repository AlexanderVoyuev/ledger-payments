-- Accounts get a kind (book-journal-entry.md Q5). A customer opens CUSTOMER accounts, so it is the default; the
-- bank's own accounts are created here.
ALTER TABLE account ADD COLUMN kind varchar(10) NOT NULL DEFAULT 'CUSTOMER';
ALTER TABLE account ADD CONSTRAINT account_kind_known
    CHECK (kind IN ('CUSTOMER', 'FEE', 'SETTLEMENT', 'FX', 'SUSPENSE'));

-- Only a customer's account has an owner; the bank's own accounts have none, so no customer id can ever own one.
ALTER TABLE account ALTER COLUMN owner_id DROP NOT NULL;
ALTER TABLE account ADD CONSTRAINT account_owned_only_by_customer CHECK ((kind = 'CUSTOMER') = (owner_id IS NOT NULL));

-- The last line of defence against a balance below zero now applies to CUSTOMER and FEE accounts only, and is just as
-- strict for them. SETTLEMENT, FX and SUSPENSE may go below zero: SETTLEMENT -100.00 EUR records 100.00 EUR that came
-- in from outside (Q6, ADR 8).
ALTER TABLE account DROP CONSTRAINT account_no_overdraft;
ALTER TABLE account ADD CONSTRAINT account_no_overdraft CHECK (kind NOT IN ('CUSTOMER', 'FEE') OR balance_minor >= 0);

-- One SETTLEMENT account and 8 FEE sub-accounts per supported currency (Q5). 8 is a default the fee story may change.
INSERT INTO account (id, currency, kind, owner_id, is_default, status, opened_at)
SELECT gen_random_uuid(), currency, 'SETTLEMENT', NULL, false, 'OPEN', now()
FROM (VALUES ('EUR'), ('USD')) AS supported (currency);

INSERT INTO account (id, currency, kind, owner_id, is_default, status, opened_at)
SELECT gen_random_uuid(), currency, 'FEE', NULL, false, 'OPEN', now()
FROM (VALUES ('EUR'), ('USD')) AS supported (currency), generate_series(1, 8);
