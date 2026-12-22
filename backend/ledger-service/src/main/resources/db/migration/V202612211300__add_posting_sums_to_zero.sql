-- The last line of defence for CLAUDE.md rule 1: the postings of an entry sum to zero in each currency. The service
-- checks it first; this fails any commit that gets past it. Deferred to the commit, because the postings of one entry
-- are inserted one at a time and balance only once all of them are in.
CREATE FUNCTION posting_sums_to_zero() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    unbalanced varchar(3);
BEGIN
    SELECT currency INTO unbalanced
    FROM posting
    WHERE entry_id = NEW.entry_id
    GROUP BY currency
    HAVING sum(amount_minor) <> 0
    LIMIT 1;
    IF unbalanced IS NOT NULL THEN
        RAISE EXCEPTION 'The postings of entry % do not sum to zero in %', NEW.entry_id, unbalanced
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER posting_sums_to_zero
    AFTER INSERT ON posting
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION posting_sums_to_zero();
