package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal

/** The ledger gave nothing back, and [code] says why (reverse-transfer.md Rule 4). */
internal class ReversalRefusedException(
    val code: String,
    detail: String,
) : RuntimeException(detail)

/** When the ledger knows no booking of a completed transfer, the officer can do nothing about it (Rule 4). */
internal fun problemOf(refusal: ReversalRefusal): RuntimeException =
    when (refusal) {
        ReversalRefusal.InsufficientFunds -> {
            ReversalRefusedException(codeOf(refusal), "The receiver does not hold the amount any more")
        }

        ReversalRefusal.AccountClosed -> {
            ReversalRefusedException(codeOf(refusal), "One of the two accounts is closed")
        }

        ReversalRefusal.NothingToReverse -> {
            TransferNotReversibleException()
        }
    }

/** What the ledger said, for an officer who looks the transfer up (reverse-transfer.md Q5). */
internal fun codeOf(refusal: ReversalRefusal) =
    when (refusal) {
        ReversalRefusal.InsufficientFunds -> "INSUFFICIENT_FUNDS"
        ReversalRefusal.AccountClosed -> "ACCOUNT_CLOSED"
        ReversalRefusal.NothingToReverse -> "ENTRY_NOT_FOUND"
    }
