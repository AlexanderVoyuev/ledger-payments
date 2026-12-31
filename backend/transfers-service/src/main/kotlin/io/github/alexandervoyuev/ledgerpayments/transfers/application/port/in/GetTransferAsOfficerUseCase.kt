package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId

/** Only for a bank officer. A customer uses [GetTransferUseCase], which never shows a reversal. */
interface GetTransferAsOfficerUseCase {
    /** Any customer's transfer as it is now, or null when there is none (reverse-transfer.md Q1). */
    fun get(id: TransferId): TransferWithReversals?
}

/** @property reversals every one that was asked for, whatever became of it, oldest first */
data class TransferWithReversals(
    val transfer: Transfer,
    val reversals: List<Reversal>,
)
