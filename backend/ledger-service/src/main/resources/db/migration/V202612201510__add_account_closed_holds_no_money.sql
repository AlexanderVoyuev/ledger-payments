-- The last line of defence: a closed account never holds money (close-account.md Rule 1). The service closes only an
-- empty account, and bookings must refuse a closed one (Rule 3); this fails any write that gets past both.
ALTER TABLE account ADD CONSTRAINT account_closed_holds_no_money CHECK (status <> 'CLOSED' OR balance_minor = 0);
