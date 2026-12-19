-- The key store for account requests: which account a customer's request key opened. A key belongs to one customer,
-- so the primary key is the pair, and it lets only one of two simultaneous requests with the same key be saved.
-- The request is saved before its account, so the account is checked at commit.
-- A key is remembered for 24 hours after received_at; after that, a new request with the key replaces the row.
CREATE TABLE account_request (
    customer_id     uuid         NOT NULL,
    idempotency_key varchar(255) NOT NULL,
    currency        varchar(3)   NOT NULL,
    account_id      uuid         NOT NULL REFERENCES account (id) DEFERRABLE INITIALLY DEFERRED,
    received_at     timestamptz  NOT NULL,
    PRIMARY KEY (customer_id, idempotency_key)
);
