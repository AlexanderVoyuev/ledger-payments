package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REQUEST
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RequestKey
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRequest
import org.jooq.DSLContext
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.select
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * One statement claims a free key and replaces a forgotten one, so two requests that reuse a forgotten key at the same
 * moment still create one transfer. PostgreSQL makes it wait for another transaction that is claiming the same key.
 */
@Repository
internal class TransferRequestPersistenceAdapter(
    private val jooq: DSLContext,
) : TransferRequestRepository {
    override fun claim(request: TransferRequest): Boolean =
        jooq
            .insertInto(TRANSFER_REQUEST)
            .set(TRANSFER_REQUEST.CUSTOMER_ID, request.customer.value)
            .set(TRANSFER_REQUEST.IDEMPOTENCY_KEY, request.key)
            .set(TRANSFER_REQUEST.TRANSFER_ID, request.transfer.value)
            .set(TRANSFER_REQUEST.RECEIVED_AT, request.receivedAt)
            .onConflict(TRANSFER_REQUEST.CUSTOMER_ID, TRANSFER_REQUEST.IDEMPOTENCY_KEY)
            .doUpdate()
            .set(TRANSFER_REQUEST.TRANSFER_ID, excluded(TRANSFER_REQUEST.TRANSFER_ID))
            .set(TRANSFER_REQUEST.RECEIVED_AT, excluded(TRANSFER_REQUEST.RECEIVED_AT))
            .where(TRANSFER_REQUEST.RECEIVED_AT.le(RequestKey.rememberedAfter(request.receivedAt)))
            .execute() == 1

    override fun findTransfer(
        customer: CustomerId,
        key: String,
        now: Instant,
    ): Transfer? =
        jooq
            .selectFrom(TRANSFER)
            .where(
                TRANSFER.ID.eq(
                    select(TRANSFER_REQUEST.TRANSFER_ID)
                        .from(TRANSFER_REQUEST)
                        .where(TRANSFER_REQUEST.CUSTOMER_ID.eq(customer.value))
                        .and(TRANSFER_REQUEST.IDEMPOTENCY_KEY.eq(key))
                        .and(TRANSFER_REQUEST.RECEIVED_AT.gt(RequestKey.rememberedAfter(now))),
                ),
            ).fetchOne()
            ?.let(::transferOf)
}
