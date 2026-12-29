package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection

/** Turns a stored REJECTED transfer into a problem body, which carries its id (send-transfer.md Q14). */
internal class TransferRejectedException(
    val id: TransferId,
    val reason: TransferRejection,
) : RuntimeException("Transfer ${id.value} was rejected")

/** The same name when a transfer is refused at once and when it is looked up later (send-transfer.md Q14, Q18). */
internal fun codeOf(reason: TransferRejection) =
    when (reason) {
        TransferRejection.InsufficientFunds -> "INSUFFICIENT_FUNDS"
        TransferRejection.AccountClosed -> "ACCOUNT_CLOSED"
        TransferRejection.CurrencyMismatch -> "CURRENCY_MISMATCH"
    }
