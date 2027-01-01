-- The transactional outbox (publish-transfer-events.md Rule 1): what became of a transfer and the event that says so are
-- stored in one transaction, together or not at all. A relay publishes the events to Kafka afterwards.
-- event_key is the id of the transfer (Q3). No foreign key: the outbox is a queue, and the transfer is the record (Rule 6).
-- seq is the order to publish in. An event is inserted while its transaction holds the lock on its transfer, so the
-- numbers of one transfer rise in the order things happened (Rule 3): never cache the sequence above 1.
-- event_id is given once, when the event is stored, so an event that is sent twice has the same id both times and a
-- consumer can skip the repeat (Rule 4).
-- published_at is when Kafka took the event; null while it waits. The relay marks every event, and never remembers only the
-- last seq it published: a transaction can commit after a later one was published, and its event would be skipped for ever.
CREATE TABLE outbox_event (
    seq          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id     uuid  NOT NULL DEFAULT gen_random_uuid(),
    event_key    uuid  NOT NULL,
    payload      jsonb NOT NULL,
    published_at timestamptz
);

-- The relay looks for waiting events several times a second, and nearly all events are published.
CREATE INDEX outbox_event_waiting ON outbox_event (seq) WHERE published_at IS NULL;
