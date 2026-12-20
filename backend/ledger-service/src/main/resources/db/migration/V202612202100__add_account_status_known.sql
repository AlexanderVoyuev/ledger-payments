-- The last line of defence: an account is open or closed, and nothing else. A closed account never opens again
-- (close-account.md Q1), so these two are the only states.
ALTER TABLE account ADD CONSTRAINT account_status_known CHECK (status IN ('OPEN', 'CLOSED'));
