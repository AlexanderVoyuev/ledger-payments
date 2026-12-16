-- One database and one login role per service. Local development only: the passwords are not secrets.
CREATE ROLE ledger_app LOGIN PASSWORD 'ledger_app';
CREATE DATABASE ledger_db OWNER ledger_app;
REVOKE CONNECT ON DATABASE ledger_db FROM PUBLIC;

CREATE ROLE transfers_app LOGIN PASSWORD 'transfers_app';
CREATE DATABASE transfers_db OWNER transfers_app;
REVOKE CONNECT ON DATABASE transfers_db FROM PUBLIC;
