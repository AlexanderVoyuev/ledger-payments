-- One database per service. Local development only: the passwords are not secrets.
-- ledger_owner owns ledger_db and runs its migrations; ledger-service connects as ledger_app, which may add journal
-- entries and postings but never change or delete them (book-journal-entry.md Q8).
CREATE ROLE ledger_owner LOGIN PASSWORD 'ledger_owner';
CREATE ROLE ledger_app LOGIN PASSWORD 'ledger_app';
CREATE DATABASE ledger_db OWNER ledger_owner;
REVOKE CONNECT ON DATABASE ledger_db FROM PUBLIC;
GRANT CONNECT ON DATABASE ledger_db TO ledger_app;

CREATE ROLE transfers_app LOGIN PASSWORD 'transfers_app';
CREATE DATABASE transfers_db OWNER transfers_app;
REVOKE CONNECT ON DATABASE transfers_db FROM PUBLIC;
