-- When Kafka took the event; null while it waits (publish-journal-entries.md Rule 1). The relay marks every event, and
-- never remembers only the last seq it published: a booking can commit after a later one was published, and its events
-- would then be skipped for ever.
ALTER TABLE outbox_event ADD COLUMN published_at timestamptz;

-- The relay looks for waiting events several times a second, and nearly all events are published.
CREATE INDEX outbox_event_waiting ON outbox_event (seq) WHERE published_at IS NULL;

-- The service may mark an event, but never change what it says.
GRANT UPDATE (published_at) ON outbox_event TO ledger_app;
