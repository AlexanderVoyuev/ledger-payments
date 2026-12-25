-- The keepalive of V202612251400 does not run while PostgreSQL waits for a client to acknowledge an answer. A host that
-- disappears at that moment would keep its locks until TCP gives up sending: with Linux defaults after about 15 minutes.
-- An answer that is not acknowledged within 30 seconds now closes the connection, so another copy still takes over
-- within one minute (publish-journal-entries.md Rule 3, Q12). It limits the network only, never how long a statement
-- runs. In milliseconds, for connections opened from now on.
DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I SET tcp_user_timeout = 30000', current_database());
END
$$;
