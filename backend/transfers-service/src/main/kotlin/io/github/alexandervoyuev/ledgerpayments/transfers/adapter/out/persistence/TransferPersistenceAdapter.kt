package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import org.jooq.DSLContext
import org.springframework.stereotype.Repository

@Repository
internal class TransferPersistenceAdapter(
    private val jooq: DSLContext,
) : TransferRepository {
    override fun add(transfer: Transfer) {
        jooq
            .insertInto(TRANSFER)
            .set(TRANSFER.ID, transfer.id.value)
            .set(TRANSFER.SENDER_ID, transfer.sender.value)
            .set(TRANSFER.FROM_ACCOUNT_ID, transfer.from.value)
            .set(TRANSFER.TO_ACCOUNT_ID, transfer.to.value)
            .set(TRANSFER.AMOUNT_MINOR, transfer.amount.minor)
            .set(TRANSFER.CURRENCY, transfer.amount.currency.name)
            .set(TRANSFER.FEE_MINOR, transfer.fee.minor)
            .set(TRANSFER.FEE_ACCOUNT_ID, transfer.feeAccount?.value)
            .set(TRANSFER.STATE, nameOf(transfer.state))
            .set(TRANSFER.REJECTION_REASON, reasonOf(transfer.state))
            .set(TRANSFER.CREATED_AT, transfer.createdAt)
            .execute()
    }

    override fun update(transfer: Transfer) {
        val updated =
            jooq
                .update(TRANSFER)
                .set(TRANSFER.STATE, nameOf(transfer.state))
                .set(TRANSFER.REJECTION_REASON, reasonOf(transfer.state))
                .set(TRANSFER.REVERSED_AT, (transfer.state as? TransferState.Reversed)?.at)
                .where(TRANSFER.ID.eq(transfer.id.value))
                .and(TRANSFER.STATE.`in`(statesBefore(transfer.state).map(::nameOf)))
                .execute()
        check(updated == 1) { "Transfer ${transfer.id.value} is not stored, or cannot become ${transfer.state}" }
    }

    override fun findById(id: TransferId): Transfer? =
        jooq.fetchOne(TRANSFER, TRANSFER.ID.eq(id.value))?.let(::transferOf)

    override fun findForUpdate(id: TransferId): Transfer =
        jooq
            .selectFrom(TRANSFER)
            .where(TRANSFER.ID.eq(id.value))
            .forUpdate()
            .fetchSingle()
            .let(::transferOf)

    private fun statesBefore(next: TransferState): List<TransferState> =
        when (next) {
            is TransferState.Reversed -> {
                listOf(TransferState.Completed)
            }

            TransferState.Requested, TransferState.Pending, TransferState.Completed, is TransferState.Rejected -> {
                listOf(TransferState.Requested, TransferState.Pending)
            }
        }
}
