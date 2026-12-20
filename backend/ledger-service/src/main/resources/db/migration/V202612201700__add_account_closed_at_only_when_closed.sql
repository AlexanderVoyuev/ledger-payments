-- The last line of defence (close-account.md Q5): a closed account has a closing time, and an open account has none.
ALTER TABLE account ADD CONSTRAINT account_closed_at_only_when_closed CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL));
