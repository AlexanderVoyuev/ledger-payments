-- OPEN or CLOSED. Closing is final: a closed account stays, because its postings point at it.
-- Every existing account is open: none could be closed before this column.
ALTER TABLE account ADD COLUMN status varchar(6) NOT NULL DEFAULT 'OPEN';

-- From now on every new account says its status.
ALTER TABLE account ALTER COLUMN status DROP DEFAULT;
