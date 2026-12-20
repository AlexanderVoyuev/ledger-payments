-- What a request did to its account. A key belongs to one intended action, whatever kind it is, so opening and closing
-- share this store and its primary key. Every earlier request opened an account; new requests must say their kind.
ALTER TABLE account_request
    ADD COLUMN kind varchar(5) NOT NULL DEFAULT 'OPEN'
        CONSTRAINT account_request_kind_known CHECK (kind IN ('OPEN', 'CLOSE'));

ALTER TABLE account_request
    ALTER COLUMN kind DROP DEFAULT;
