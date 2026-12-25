-- A host that disappears cannot close its connections, and its sessions keep their locks until PostgreSQL notices: with
-- Linux defaults after about two hours. Another copy must take over publishing within one minute
-- (publish-journal-entries.md Rule 3, Q12). So an idle connection is checked after 15 seconds, and is closed when 3
-- checks, 5 seconds apart, get no answer: after about 30 seconds.
-- For every session of the service, not only the relay's: a host lost in the middle of a booking frees its accounts too.
-- It applies to connections opened from now on. The database has another name in the tests.
DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I SET tcp_keepalives_idle = 15', current_database());
    EXECUTE format('ALTER DATABASE %I SET tcp_keepalives_interval = 5', current_database());
    EXECUTE format('ALTER DATABASE %I SET tcp_keepalives_count = 3', current_database());
END
$$;
