-- A bank officer's request to reverse a transfer: who asked, when and why (reverse-transfer.md Rule 7).
-- It is a record of its own, stored before ledger-service is asked, and the transfer stays COMPLETED meanwhile (Q6).
-- One that ledger-service refused is kept too, always with the reason of the refusal (Q5).
CREATE TABLE transfer_reversal (
    id             uuid         PRIMARY KEY,
    transfer_id    uuid         NOT NULL REFERENCES transfer (id),
    officer_id     uuid         NOT NULL,
    reason         varchar(500) NOT NULL,
    state          varchar(20)  NOT NULL,
    refusal_reason varchar(40),
    requested_at   timestamptz  NOT NULL,
    -- When the recovery job asks ledger-service again (Rule 6). Both are empty until it has taken the reversal once, as
    -- for a transfer.
    recovery_attempts integer,
    recovery_due_at   timestamptz,
    CONSTRAINT transfer_reversal_state_known CHECK (state IN ('PENDING', 'DONE', 'REFUSED')),
    CONSTRAINT transfer_reversal_refusal_reason_known
        CHECK (refusal_reason IN ('INSUFFICIENT_FUNDS', 'ACCOUNT_CLOSED', 'ENTRY_NOT_FOUND')),
    CONSTRAINT transfer_reversal_reason_only_when_refused CHECK ((state = 'REFUSED') = (refusal_reason IS NOT NULL)),
    CONSTRAINT transfer_reversal_recovery_due_after_attempt
        CHECK ((recovery_attempts IS NULL) = (recovery_due_at IS NULL)),
    CONSTRAINT transfer_reversal_recovery_attempts_counted CHECK (recovery_attempts > 0)
);

-- The job looks often, and almost every reversal is decided.
CREATE INDEX transfer_reversal_unfinished ON transfer_reversal (requested_at) WHERE state = 'PENDING';

-- Two officers may ask at the same moment, and only one of them may go on to ledger-service (Rules 5 and 6). A refused
-- reversal is over, so it does not stand in the way of a new one (Rule 4).
CREATE UNIQUE INDEX transfer_reversal_one_at_a_time ON transfer_reversal (transfer_id) WHERE state <> 'REFUSED';

-- A bank officer sees every reversal of a transfer, the refused ones too, oldest first (Q10).
CREATE INDEX transfer_reversal_history ON transfer_reversal (transfer_id, requested_at);

-- The key store: which reversal an officer's request key asked for (Rule 5). It works like transfer_request: a key belongs
-- to one officer, is claimed before its reversal is stored, and is remembered for 24 hours after received_at.
CREATE TABLE transfer_reversal_request (
    officer_id      uuid         NOT NULL,
    idempotency_key varchar(255) NOT NULL,
    reversal_id     uuid         NOT NULL REFERENCES transfer_reversal (id) DEFERRABLE INITIALLY DEFERRED,
    received_at     timestamptz  NOT NULL,
    PRIMARY KEY (officer_id, idempotency_key)
);

-- A completed transfer becomes REVERSED once ledger-service has booked its reversal (Rule 3), and then it always has the
-- time of that booking, which its sender sees (Q13).
ALTER TABLE transfer
    ADD COLUMN reversed_at timestamptz,
    ADD CONSTRAINT transfer_reversed_at_only_when_reversed CHECK ((state = 'REVERSED') = (reversed_at IS NOT NULL)),
    DROP CONSTRAINT transfer_state_known,
    ADD CONSTRAINT transfer_state_known
        CHECK (state IN ('REQUESTED', 'PENDING', 'COMPLETED', 'REJECTED', 'REVERSED'));
