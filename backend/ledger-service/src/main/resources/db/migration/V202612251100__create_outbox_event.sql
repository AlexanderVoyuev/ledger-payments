-- The transactional outbox (publish-journal-entries.md Rule 1): the events of a booking are inserted in its transaction,
-- so an entry and its events are stored together or not at all. A relay publishes them to Kafka afterwards.
-- One event per posting, and event_key is its account's id (Q1). No foreign key: the outbox is a queue, not a record.
-- seq is the order to publish in. An event is inserted while its booking holds its account's lock, so the numbers of one
-- account rise in the order of its balance (Rule 3), as posting.seq does (ADR 10): never cache the sequence above 1.
CREATE TABLE outbox_event (
    seq       bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_key uuid  NOT NULL,
    payload   jsonb NOT NULL
);

GRANT SELECT, INSERT ON outbox_event TO ledger_app;
