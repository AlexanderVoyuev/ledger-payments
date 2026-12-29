-- The fee and the fee account of ledger-service it goes to (send-transfer.md Rule 4, Q5). A retry must ask for the same
-- booking, so both are kept with the transfer (ADR 7).
-- Transfers from before this migration were booked without a fee.
ALTER TABLE transfer
    ADD COLUMN fee_minor bigint NOT NULL DEFAULT 0,
    ADD COLUMN fee_account_id uuid,
    ADD CONSTRAINT transfer_fee_not_negative CHECK (fee_minor >= 0),
    ADD CONSTRAINT transfer_fee_has_account CHECK (fee_minor = 0 OR fee_account_id IS NOT NULL);

-- From now on a transfer that does not say its fee is a mistake, not a free one.
ALTER TABLE transfer ALTER COLUMN fee_minor DROP DEFAULT;
