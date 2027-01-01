package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferEventPublisher
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant

/** Writes the events to the service's own outbox. Nothing is sent to Kafka from here. */
@Repository
internal class OutboxWriter(
    private val jooq: DSLContext,
    private val json: JsonMapper,
    private val clock: Clock,
) : TransferEventPublisher {
    override fun publish(
        transfer: Transfer,
        at: Instant,
    ) {
        jooq
            .insertInto(OUTBOX_EVENT)
            .set(OUTBOX_EVENT.EVENT_KEY, transfer.id.value)
            .set(OUTBOX_EVENT.PAYLOAD, JSONB.valueOf(json.writeValueAsString(TransferEvent.of(transfer, at))))
            .set(OUTBOX_EVENT.STORED_AT, clock.instant())
            .execute()
    }
}
