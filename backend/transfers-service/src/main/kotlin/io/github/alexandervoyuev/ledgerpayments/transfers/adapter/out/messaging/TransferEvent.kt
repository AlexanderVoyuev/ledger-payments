package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import com.fasterxml.jackson.annotation.JsonInclude
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import java.time.Instant
import java.util.UUID

/**
 * What consumers read. It says everything about its transfer, so none has to have read an earlier event, and its fields
 * have the names of the API. It names no customer, and neither who reversed a transfer nor why
 * (publish-transfer-events.md Rule 2, Q4). Consumers rely on its format, which is a contract for each type in
 * `events-contract`, such as `transfer-completed.v1.schema.json` (Rule 7).
 *
 * @property type one per outcome (Q6)
 * @property version of the format of this type. It changes only when existing consumers could misread an event (Rule 7)
 * @property feeMinor also when it is 0. For a rejected transfer, what it would have cost
 * @property rejectionReason only for a rejected transfer; otherwise the field is left out
 * @property completedAt when the ledger booked the transfer (Q5). Of the last three, an event has only its own
 * @property rejectedAt when the refusal was stored
 * @property reversedAt when the ledger booked the reversal
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class TransferEvent(
    val type: String,
    val version: Int,
    val transferId: UUID,
    val fromAccountId: UUID,
    val toAccountId: UUID,
    val amountMinor: Long,
    val feeMinor: Long,
    val currency: String,
    val createdAt: Instant,
    val rejectionReason: String? = null,
    val completedAt: Instant? = null,
    val rejectedAt: Instant? = null,
    val reversedAt: Instant? = null,
) {
    companion object {
        fun of(
            transfer: Transfer,
            at: Instant,
        ): TransferEvent =
            when (val state = transfer.state) {
                TransferState.Completed -> {
                    about(transfer, "TRANSFER_COMPLETED").copy(completedAt = at)
                }

                is TransferState.Rejected -> {
                    about(transfer, "TRANSFER_REJECTED").copy(rejectionReason = codeOf(state.reason), rejectedAt = at)
                }

                is TransferState.Reversed -> {
                    about(transfer, "TRANSFER_REVERSED").copy(reversedAt = at)
                }

                TransferState.Requested, TransferState.Pending -> {
                    error("There is no event for transfer ${transfer.id.value}, which is $state")
                }
            }

        private fun about(
            transfer: Transfer,
            type: String,
        ) = TransferEvent(
            type = type,
            version = 1,
            transferId = transfer.id.value,
            fromAccountId = transfer.from.value,
            toAccountId = transfer.to.value,
            amountMinor = transfer.amount.minor,
            feeMinor = transfer.fee.minor,
            currency = transfer.amount.currency.name,
            createdAt = transfer.createdAt,
        )

        private fun codeOf(reason: TransferRejection) =
            when (reason) {
                TransferRejection.InsufficientFunds -> "INSUFFICIENT_FUNDS"
                TransferRejection.AccountClosed -> "ACCOUNT_CLOSED"
                TransferRejection.CurrencyMismatch -> "CURRENCY_MISMATCH"
            }
    }
}
