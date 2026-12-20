-- When a closed account closed (close-account.md Rule 4). An open account has none.
ALTER TABLE account ADD COLUMN closed_at timestamptz;
