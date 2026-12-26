-- The event's own id, given once when its booking stores it, so an event that is sent twice has the same id both times and
-- a consumer can skip the repeat (publish-journal-entries.md Rule 4). The service may not change it: it may only update
-- published_at.
ALTER TABLE outbox_event ADD COLUMN event_id uuid NOT NULL DEFAULT gen_random_uuid();
