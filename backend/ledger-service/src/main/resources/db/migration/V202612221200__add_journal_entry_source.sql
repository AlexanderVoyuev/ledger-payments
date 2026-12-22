-- Who asked for each booking, their own id for it, its kind, and when it was booked (book-journal-entry.md Rule 4,
-- Rule 5). A booking is unique by caller, id and kind (Q9), even if the service misses it: a booking claims its id with
-- INSERT ... ON CONFLICT DO NOTHING against this key, so a retry finds the first entry instead of booking again.
ALTER TABLE journal_entry
    ADD COLUMN source    varchar(100),
    ADD COLUMN source_id varchar(255),
    ADD COLUMN kind      varchar(20),
    ADD COLUMN booked_at timestamptz;

ALTER TABLE journal_entry ADD CONSTRAINT journal_entry_one_per_request UNIQUE (source, source_id, kind);
