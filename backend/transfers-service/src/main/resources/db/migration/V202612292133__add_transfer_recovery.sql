-- When the recovery job asks ledger-service again about an unfinished transfer (send-transfer.md Q10, ADR 7).
-- Until the job has taken it once, that follows from its state and created_at, and both columns are empty.
ALTER TABLE transfer
    ADD COLUMN recovery_attempts integer,
    ADD COLUMN recovery_due_at timestamptz,
    ADD CONSTRAINT transfer_recovery_due_after_attempt
        CHECK ((recovery_attempts IS NULL) = (recovery_due_at IS NULL)),
    ADD CONSTRAINT transfer_recovery_attempts_counted CHECK (recovery_attempts > 0);

-- The job looks often, and almost every transfer is finished.
CREATE INDEX transfer_unfinished ON transfer (created_at) WHERE state IN ('REQUESTED', 'PENDING');
