package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL_REQUEST
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RequestKey
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRequest
import org.jooq.DSLContext
import org.jooq.impl.DSL.excluded
import org.jooq.impl.DSL.select
import org.springframework.stereotype.Repository
import java.time.Instant

/** Claims a key in one statement, for the reasons given at [TransferRequestPersistenceAdapter]. */
@Repository
internal class ReversalRequestPersistenceAdapter(
    private val jooq: DSLContext,
) : ReversalRequestRepository {
    override fun claim(request: ReversalRequest): Boolean =
        jooq
            .insertInto(TRANSFER_REVERSAL_REQUEST)
            .set(TRANSFER_REVERSAL_REQUEST.OFFICER_ID, request.officer.value)
            .set(TRANSFER_REVERSAL_REQUEST.IDEMPOTENCY_KEY, request.key)
            .set(TRANSFER_REVERSAL_REQUEST.REVERSAL_ID, request.reversal.value)
            .set(TRANSFER_REVERSAL_REQUEST.RECEIVED_AT, request.receivedAt)
            .onConflict(TRANSFER_REVERSAL_REQUEST.OFFICER_ID, TRANSFER_REVERSAL_REQUEST.IDEMPOTENCY_KEY)
            .doUpdate()
            .set(TRANSFER_REVERSAL_REQUEST.REVERSAL_ID, excluded(TRANSFER_REVERSAL_REQUEST.REVERSAL_ID))
            .set(TRANSFER_REVERSAL_REQUEST.RECEIVED_AT, excluded(TRANSFER_REVERSAL_REQUEST.RECEIVED_AT))
            .where(TRANSFER_REVERSAL_REQUEST.RECEIVED_AT.le(RequestKey.rememberedAfter(request.receivedAt)))
            .execute() == 1

    override fun release(request: ReversalRequest) {
        val released =
            jooq
                .deleteFrom(TRANSFER_REVERSAL_REQUEST)
                .where(TRANSFER_REVERSAL_REQUEST.OFFICER_ID.eq(request.officer.value))
                .and(TRANSFER_REVERSAL_REQUEST.IDEMPOTENCY_KEY.eq(request.key))
                .and(TRANSFER_REVERSAL_REQUEST.REVERSAL_ID.eq(request.reversal.value))
                .execute()
        check(released == 1) { "The key of reversal ${request.reversal.value} was not claimed" }
    }

    override fun findReversal(
        officer: OfficerId,
        key: String,
        now: Instant,
    ): Reversal? =
        jooq
            .selectFrom(TRANSFER_REVERSAL)
            .where(
                TRANSFER_REVERSAL.ID.eq(
                    select(TRANSFER_REVERSAL_REQUEST.REVERSAL_ID)
                        .from(TRANSFER_REVERSAL_REQUEST)
                        .where(TRANSFER_REVERSAL_REQUEST.OFFICER_ID.eq(officer.value))
                        .and(TRANSFER_REVERSAL_REQUEST.IDEMPOTENCY_KEY.eq(key))
                        .and(TRANSFER_REVERSAL_REQUEST.RECEIVED_AT.gt(RequestKey.rememberedAfter(now))),
                ),
            ).fetchOne()
            ?.let(::reversalOf)
}
