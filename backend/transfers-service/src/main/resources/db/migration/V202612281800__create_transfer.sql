-- A customer's request to send money, and what became of it. The money itself moves in ledger-service.
-- The accounts belong to ledger-service, so their ids have no foreign key.
-- Only a rejection that ledger-service decides or confirms is stored (send-transfer.md Q2), and it always has its reason.
CREATE TABLE transfer (
    id               uuid        PRIMARY KEY,
    sender_id        uuid        NOT NULL,
    from_account_id  uuid        NOT NULL,
    to_account_id    uuid        NOT NULL,
    amount_minor     bigint      NOT NULL,
    currency         varchar(3)  NOT NULL,
    state            varchar(20) NOT NULL,
    rejection_reason varchar(40),
    created_at       timestamptz NOT NULL,
    CONSTRAINT transfer_between_two_accounts CHECK (from_account_id <> to_account_id),
    CONSTRAINT transfer_moves_money CHECK (amount_minor > 0),
    CONSTRAINT transfer_state_known CHECK (state IN ('REQUESTED', 'PENDING', 'COMPLETED', 'REJECTED')),
    CONSTRAINT transfer_rejection_reason_known
        CHECK (rejection_reason IN ('INSUFFICIENT_FUNDS', 'ACCOUNT_CLOSED', 'CURRENCY_MISMATCH')),
    CONSTRAINT transfer_reason_only_when_rejected CHECK ((state = 'REJECTED') = (rejection_reason IS NOT NULL))
);
