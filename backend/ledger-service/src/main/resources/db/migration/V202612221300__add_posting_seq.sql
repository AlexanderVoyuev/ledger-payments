-- The order in which postings changed their accounts' balances (posting-history.md Rule 1, Q1). A posting is inserted
-- while its booking holds its account's lock, so the next posting on that account takes its number only after this
-- booking commits, and numbers on one account rise in the order of its balances. booked_at cannot give that order: a
-- booking takes its time before it locks (ADR 9). The sequence keeps its default cache of 1, so no session holds back
-- a block of numbers that would let a later posting take a smaller one. Generated always: the service never sets it.
-- Postings stored before this get numbers in the order the table returns them; none exist outside tests.
ALTER TABLE posting ADD COLUMN seq bigint GENERATED ALWAYS AS IDENTITY;
ALTER TABLE posting ADD CONSTRAINT posting_seq_unique UNIQUE (seq);
CREATE INDEX posting_account_history ON posting (account_id, seq);
