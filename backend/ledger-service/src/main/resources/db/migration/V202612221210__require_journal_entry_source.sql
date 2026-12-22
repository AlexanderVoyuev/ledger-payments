-- Every entry is now created by claiming its caller's request id, with its time (book-journal-entry.md Rules 4 and 5),
-- so none may be stored without them.
ALTER TABLE journal_entry
    ALTER COLUMN source    SET NOT NULL,
    ALTER COLUMN source_id SET NOT NULL,
    ALTER COLUMN kind      SET NOT NULL,
    ALTER COLUMN booked_at SET NOT NULL;
