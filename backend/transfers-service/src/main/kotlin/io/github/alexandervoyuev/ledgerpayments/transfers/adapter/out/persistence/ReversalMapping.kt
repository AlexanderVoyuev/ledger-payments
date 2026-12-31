package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.TransferReversalRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId

internal fun reversalOf(row: TransferReversalRecord) =
    Reversal(
        id = ReversalId(row.id),
        transfer = TransferId(row.transferId),
        officer = OfficerId(row.officerId),
        reason = row.reason,
        state = stateOf(row),
        requestedAt = row.requestedAt,
    )

internal fun nameOf(state: ReversalState) =
    when (state) {
        ReversalState.Pending -> "PENDING"
        ReversalState.Done -> "DONE"
        is ReversalState.Refused -> "REFUSED"
    }

private fun stateOf(row: TransferReversalRecord): ReversalState =
    when (row.state) {
        "PENDING" -> ReversalState.Pending
        "DONE" -> ReversalState.Done
        "REFUSED" -> ReversalState.Refused(refusalOf(row))
        else -> error("Reversal ${row.id} has the unknown state ${row.state}")
    }

internal fun refusalReasonOf(state: ReversalState) =
    when (state) {
        is ReversalState.Refused -> nameOf(state.reason)
        ReversalState.Pending, ReversalState.Done -> null
    }

/** The codes of the ledger, so the bank sees what it said. */
private fun nameOf(refusal: ReversalRefusal) =
    when (refusal) {
        ReversalRefusal.InsufficientFunds -> "INSUFFICIENT_FUNDS"
        ReversalRefusal.AccountClosed -> "ACCOUNT_CLOSED"
        ReversalRefusal.NothingToReverse -> "ENTRY_NOT_FOUND"
    }

private fun refusalOf(row: TransferReversalRecord): ReversalRefusal =
    when (row.refusalReason) {
        "INSUFFICIENT_FUNDS" -> ReversalRefusal.InsufficientFunds
        "ACCOUNT_CLOSED" -> ReversalRefusal.AccountClosed
        "ENTRY_NOT_FOUND" -> ReversalRefusal.NothingToReverse
        else -> error("Reversal ${row.id} has the unknown refusal reason ${row.refusalReason}")
    }
