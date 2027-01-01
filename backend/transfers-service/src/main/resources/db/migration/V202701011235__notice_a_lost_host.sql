-- As for ledger-service (ADR 11). A host that disappears cannot close its connections, and its sessions keep their locks
-- until PostgreSQL notices: with Linux defaults after about two hours. Another copy must take over publishing within one
-- minute (publish-transfer-events.md Q7). For every session of the service, not only the relay's: a host lost while it
-- stores the outcome of a transfer frees that transfer too, and the recovery job can finish it.
-- keepalive: an idle connection is checked after 15 seconds, and is closed when 3 checks, 5 seconds apart, get no answer.
-- tcp_user_timeout, in milliseconds: the keepalive does not run while PostgreSQL waits for a client to acknowledge an
-- answer, so an answer that is not acknowledged within 30 seconds closes the connection too. It limits the network only,
-- never how long a statement runs.
-- They apply to connections opened from now on. The database has another name in the tests.
DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I SET tcp_keepalives_idle = 15', current_database());
    EXECUTE format('ALTER DATABASE %I SET tcp_keepalives_interval = 5', current_database());
    EXECUTE format('ALTER DATABASE %I SET tcp_keepalives_count = 3', current_database());
    EXECUTE format('ALTER DATABASE %I SET tcp_user_timeout = 30000', current_database());
END
$$;
