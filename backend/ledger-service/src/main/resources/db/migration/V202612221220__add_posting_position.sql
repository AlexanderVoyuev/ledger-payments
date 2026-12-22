-- Where each posting stands in its entry, so a repeated request gets the entry back with its postings in the order
-- they were booked, as the first answer showed them (book-journal-entry.md Rule 5).
ALTER TABLE posting ADD COLUMN position integer NOT NULL;
