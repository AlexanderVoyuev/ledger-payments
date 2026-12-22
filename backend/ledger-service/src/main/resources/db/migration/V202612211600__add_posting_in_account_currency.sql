-- A posting is in its account's currency (book-journal-entry.md Rule 2), even if the service misses it: otherwise a
-- balanced EUR entry could book EUR into a USD account and create USD from nothing. The unique key lets the posting
-- refer to the pair; an account's id is already unique, so it refuses nothing on its own.
ALTER TABLE account ADD CONSTRAINT account_id_currency_key UNIQUE (id, currency);

ALTER TABLE posting ADD CONSTRAINT posting_in_account_currency
    FOREIGN KEY (account_id, currency) REFERENCES account (id, currency);
