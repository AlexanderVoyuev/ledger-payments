-- When the event was stored, so that the service can tell how long it has waited (publish-transfer-events.md Q7). The times in
-- the payload cannot: the recovery job may learn hours later when the ledger booked a transfer (Q5).
-- Events that are already stored count from now. Without the default afterwards, no event is stored without its time: the
-- service sets it from its own clock, which also measures how long the event has waited.
ALTER TABLE outbox_event ADD COLUMN stored_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE outbox_event ALTER COLUMN stored_at DROP DEFAULT;
