-- One booking: two or more postings that sum to zero (book-journal-entry.md Rule 1). Never changed or deleted: a
-- correction is a new entry.
CREATE TABLE journal_entry (
    id uuid PRIMARY KEY
);

-- One signed amount on one account inside an entry, with the account's balance right after it (Rule 4). The key
-- allows one posting per account per entry (Q3).
CREATE TABLE posting (
    entry_id            uuid       NOT NULL REFERENCES journal_entry (id),
    account_id          uuid       NOT NULL REFERENCES account (id),
    amount_minor        bigint     NOT NULL,
    currency            varchar(3) NOT NULL,
    balance_after_minor bigint     NOT NULL,
    PRIMARY KEY (entry_id, account_id)
);
