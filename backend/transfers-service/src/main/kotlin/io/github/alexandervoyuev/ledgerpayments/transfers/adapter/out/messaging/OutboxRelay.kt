package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.OutboxEventRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import org.apache.kafka.clients.producer.ProducerRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.inline
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Publishes the events that committed transactions left in the outbox (publish-transfer-events.md Rule 1). Every copy
 * of the service runs a relay, but only one publishes at a time (Q7), as in `ledger-service` (ADR 11).
 */
@Component
internal class OutboxRelay(
    private val jooq: DSLContext,
    private val kafka: KafkaTemplate<String, String>,
    private val clock: Clock,
) {
    private var nextPause = FIRST_PAUSE
    private var pausedUntil = Instant.MIN

    /**
     * Does nothing during the pause after a failed attempt (Q7), or while another copy publishes. The lock belongs to
     * the database session, so PostgreSQL frees it when this copy stops. The events are read and marked in that same
     * session: a copy that lost the lock cannot mark an event, and its run ends there.
     */
    @Scheduled(fixedDelay = 200, scheduler = OUTBOX_RELAY_SCHEDULER)
    fun publishStoredEvents() {
        if (clock.instant() < pausedUntil) return
        jooq.connection { connection ->
            val session = jooq.configuration().derive(connection).dsl()
            if (session.select(TRY_LOCK).fetchSingle().value1()) {
                try {
                    publishWaitingEvents(session)
                } finally {
                    // The connection goes back to the pool, and would keep the lock.
                    session.select(UNLOCK).fetch()
                }
            }
        }
    }

    /**
     * One event at a time, each marked only once Kafka has taken it: a failure stops the run, so nothing overtakes the
     * event that failed, and the next run starts with it again. No transaction is held open while Kafka answers.
     */
    private fun publishWaitingEvents(session: DSLContext) =
        session
            .selectFrom(OUTBOX_EVENT)
            .where(OUTBOX_EVENT.PUBLISHED_AT.isNull)
            .orderBy(OUTBOX_EVENT.SEQ)
            .limit(MOST_IN_ONE_RUN)
            .fetch()
            .forEach {
                send(it)
                markPublished(session, it)
            }

    /** Returns once Kafka has taken the event. Each failure in a row makes the pause before the next attempt longer. */
    private fun send(event: OutboxEventRecord) {
        runCatching { kafka.send(messageOf(event)).join() }
            .onSuccess { nextPause = FIRST_PAUSE }
            .onFailure {
                pausedUntil = clock.instant() + nextPause
                nextPause = minOf(nextPause.multipliedBy(2), LONGEST_PAUSE)
            }.getOrThrow()
    }

    /** The id is a header, so a consumer can skip a repeat before it reads the event (Rule 4). */
    private fun messageOf(event: OutboxEventRecord) =
        ProducerRecord(TransferEventsTopic.NAME, event.eventKey.toString(), event.payload.data()).apply {
            headers().add("event-id", event.eventId.toString().toByteArray())
        }

    private fun markPublished(
        session: DSLContext,
        event: OutboxEventRecord,
    ) = session
        .update(OUTBOX_EVENT)
        .set(OUTBOX_EVENT.PUBLISHED_AT, clock.instant())
        .where(OUTBOX_EVENT.SEQ.eq(event.seq))
        .execute()

    private companion object {
        /** The next run, 200 ms later, takes the rest. */
        const val MOST_IN_ONE_RUN = 500

        val FIRST_PAUSE: Duration = Duration.ofMillis(200)
        val LONGEST_PAUSE: Duration = Duration.ofSeconds(10)

        const val LOCK_NAME = "outbox-relay:${TransferEventsTopic.NAME}"
        val LOCK_KEY = field("hashtextextended({0}, 0)", Long::class.java, inline(LOCK_NAME))
        val TRY_LOCK = field("pg_try_advisory_lock({0})", Boolean::class.java, LOCK_KEY)
        val UNLOCK = field("pg_advisory_unlock({0})", Boolean::class.java, LOCK_KEY)
    }
}
