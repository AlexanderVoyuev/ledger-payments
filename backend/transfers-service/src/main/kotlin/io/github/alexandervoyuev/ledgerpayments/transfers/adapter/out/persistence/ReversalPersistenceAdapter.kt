package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import org.jooq.DSLContext
import org.jooq.impl.DSL.inline
import org.springframework.stereotype.Repository

/**
 * The insert names the condition of the unique index `transfer_reversal_one_at_a_time`. PostgreSQL makes it wait for
 * another transaction that is storing a reversal of the same transfer.
 */
@Repository
internal class ReversalPersistenceAdapter(
    private val jooq: DSLContext,
) : ReversalRepository {
    override fun add(reversal: Reversal): Boolean =
        jooq
            .insertInto(TRANSFER_REVERSAL)
            .set(TRANSFER_REVERSAL.ID, reversal.id.value)
            .set(TRANSFER_REVERSAL.TRANSFER_ID, reversal.transfer.value)
            .set(TRANSFER_REVERSAL.OFFICER_ID, reversal.officer.value)
            .set(TRANSFER_REVERSAL.REASON, reversal.reason)
            .set(TRANSFER_REVERSAL.STATE, nameOf(reversal.state))
            .set(TRANSFER_REVERSAL.REQUESTED_AT, reversal.requestedAt)
            .onConflict(TRANSFER_REVERSAL.TRANSFER_ID)
            .where(TRANSFER_REVERSAL.STATE.ne(inline("REFUSED")))
            .doNothing()
            .execute() == 1

    override fun update(reversal: Reversal) {
        val updated =
            jooq
                .update(TRANSFER_REVERSAL)
                .set(TRANSFER_REVERSAL.STATE, nameOf(reversal.state))
                .set(TRANSFER_REVERSAL.REFUSAL_REASON, refusalReasonOf(reversal.state))
                .where(TRANSFER_REVERSAL.ID.eq(reversal.id.value))
                .and(TRANSFER_REVERSAL.STATE.eq(nameOf(ReversalState.Pending)))
                .execute()
        check(updated == 1) { "Reversal ${reversal.id.value} is not stored, or already decided" }
    }

    override fun findForUpdate(id: ReversalId): Reversal =
        jooq
            .selectFrom(TRANSFER_REVERSAL)
            .where(TRANSFER_REVERSAL.ID.eq(id.value))
            .forUpdate()
            .fetchSingle()
            .let(::reversalOf)

    override fun findByTransfer(transfer: TransferId): List<Reversal> =
        jooq
            .selectFrom(TRANSFER_REVERSAL)
            .where(TRANSFER_REVERSAL.TRANSFER_ID.eq(transfer.value))
            .orderBy(TRANSFER_REVERSAL.REQUESTED_AT)
            .fetch()
            .map(::reversalOf)
}
