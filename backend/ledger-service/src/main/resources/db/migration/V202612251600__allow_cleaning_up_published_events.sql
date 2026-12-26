-- The service removes an event 7 days after it was published (publish-journal-entries.md Rule 6, Q8). An unpublished event
-- is a money movement that nobody was told about, so the database refuses to delete it, however old it is and whatever
-- the service asks for.
CREATE FUNCTION outbox_event_refuse_delete() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'outbox_event % is not published yet', OLD.event_id;
END
$$;

CREATE TRIGGER outbox_event_only_published_deleted BEFORE DELETE ON outbox_event
    FOR EACH ROW WHEN (OLD.published_at IS NULL) EXECUTE FUNCTION outbox_event_refuse_delete();

GRANT DELETE ON outbox_event TO ledger_app;

-- The cleanup runs every few seconds and usually finds nothing, while the table holds the events of 7 days.
CREATE INDEX outbox_event_published ON outbox_event (published_at) WHERE published_at IS NOT NULL;
