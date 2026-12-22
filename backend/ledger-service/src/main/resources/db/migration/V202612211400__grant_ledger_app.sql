-- Migrations run as the database's owner; the service connects as ledger_app (book-journal-entry.md Q8). The service
-- reads and writes accounts and request keys, and may only add journal entries and postings: never change or delete
-- them, because a correction is a new entry (CLAUDE.md rule 2). The database is the last line of defence.
GRANT SELECT, INSERT, UPDATE ON account, account_request TO ledger_app;
GRANT SELECT, INSERT ON journal_entry, posting TO ledger_app;
REVOKE UPDATE, DELETE ON journal_entry, posting FROM ledger_app;
