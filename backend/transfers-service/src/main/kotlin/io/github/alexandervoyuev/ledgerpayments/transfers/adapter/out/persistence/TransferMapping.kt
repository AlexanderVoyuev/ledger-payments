package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.TransferRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState

internal fun transferOf(row: TransferRecord) =
    Transfer(
        id = TransferId(row.id),
        sender = CustomerId(row.senderId),
        from = AccountId(row.fromAccountId),
        to = AccountId(row.toAccountId),
        amount = Money(row.amountMinor, Currency.valueOf(row.currency)),
        fee = Fee(row.feeMinor),
        state = stateOf(row),
        createdAt = row.createdAt,
        feeAccount = row.feeAccountId?.let(::AccountId),
    )

internal fun nameOf(state: TransferState) =
    when (state) {
        TransferState.Requested -> "REQUESTED"
        TransferState.Pending -> "PENDING"
        TransferState.Completed -> "COMPLETED"
        is TransferState.Rejected -> "REJECTED"
        is TransferState.Reversed -> "REVERSED"
    }

internal fun reasonOf(state: TransferState) =
    when (state) {
        is TransferState.Rejected -> nameOf(state.reason)
        TransferState.Requested, TransferState.Pending, TransferState.Completed, is TransferState.Reversed -> null
    }

private fun stateOf(row: TransferRecord): TransferState =
    when (row.state) {
        "REQUESTED" -> TransferState.Requested
        "PENDING" -> TransferState.Pending
        "COMPLETED" -> TransferState.Completed
        "REJECTED" -> TransferState.Rejected(rejectionOf(row))
        "REVERSED" -> TransferState.Reversed(checkNotNull(row.reversedAt) { "Transfer ${row.id} has no time" })
        else -> error("Transfer ${row.id} has the unknown state ${row.state}")
    }

private fun nameOf(reason: TransferRejection) =
    when (reason) {
        TransferRejection.InsufficientFunds -> "INSUFFICIENT_FUNDS"
        TransferRejection.AccountClosed -> "ACCOUNT_CLOSED"
        TransferRejection.CurrencyMismatch -> "CURRENCY_MISMATCH"
    }

private fun rejectionOf(row: TransferRecord): TransferRejection =
    when (row.rejectionReason) {
        "INSUFFICIENT_FUNDS" -> TransferRejection.InsufficientFunds
        "ACCOUNT_CLOSED" -> TransferRejection.AccountClosed
        "CURRENCY_MISMATCH" -> TransferRejection.CurrencyMismatch
        else -> error("Transfer ${row.id} has the unknown rejection reason ${row.rejectionReason}")
    }
