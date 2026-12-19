-- A customer's default account in a currency: where money sent to them by name or email arrives. At most one per
-- customer and currency, guarded here because the application chooses it.
ALTER TABLE account ADD COLUMN is_default boolean NOT NULL DEFAULT false;

-- Existing accounts: each customer gets one default per currency they hold. No column records when an account was
-- opened, so the first one cannot be known; the lowest id is a stable choice.
UPDATE account SET is_default = true
WHERE id IN (SELECT DISTINCT ON (owner_id, currency) id FROM account ORDER BY owner_id, currency, id);

-- From now on every new account says whether it is the default.
ALTER TABLE account ALTER COLUMN is_default DROP DEFAULT;
CREATE UNIQUE INDEX account_one_default_per_currency ON account (owner_id, currency) WHERE is_default;
