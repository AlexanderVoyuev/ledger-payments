-- When the account opened (close-account.md Rule 6): when a customer's default closes, their open account in the currency
-- opened earliest becomes the default.
ALTER TABLE account ADD COLUMN opened_at timestamptz;

-- An account opened before this column gets the time its opening request arrived. If a later request with the same key
-- replaced that request, the time is lost, and the account gets the time this migration runs.
UPDATE account
SET opened_at = coalesce((SELECT request.received_at FROM account_request request WHERE request.account_id = account.id), now());

ALTER TABLE account ALTER COLUMN opened_at SET NOT NULL;
