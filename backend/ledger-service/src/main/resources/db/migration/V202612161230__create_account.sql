-- Only a booking changes balance_minor; opening an account relies on the default.
CREATE TABLE account (
    id            uuid       PRIMARY KEY,
    currency      varchar(3) NOT NULL,
    balance_minor bigint     NOT NULL DEFAULT 0,
    CONSTRAINT account_no_overdraft CHECK (balance_minor >= 0)
);
