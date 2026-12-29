-- The key store: which transfer a customer's request key created (send-transfer.md Rule 5). A key belongs to one
-- customer, so the primary key is the pair, and it lets only one of two simultaneous requests with the same key in.
-- The key is claimed before its transfer is stored, so the transfer is checked at commit.
-- A key is remembered for 24 hours after received_at; after that, a new request with the key replaces the row.
CREATE TABLE transfer_request (
    customer_id     uuid         NOT NULL,
    idempotency_key varchar(255) NOT NULL,
    transfer_id     uuid         NOT NULL REFERENCES transfer (id) DEFERRABLE INITIALLY DEFERRED,
    received_at     timestamptz  NOT NULL,
    PRIMARY KEY (customer_id, idempotency_key)
);
