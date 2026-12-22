-- The role the service connects as, as in backend/postgres/init.sql. The container's own user stands in for the owner
-- that runs the migrations.
CREATE ROLE ledger_app LOGIN PASSWORD 'ledger_app';
