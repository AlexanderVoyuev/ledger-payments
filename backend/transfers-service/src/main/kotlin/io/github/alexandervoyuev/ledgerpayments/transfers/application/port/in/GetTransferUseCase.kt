package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId

interface GetTransferUseCase {
    /**
     * The transfer as it is now. Null when [customer] did not send it, the receiver included, or when there is none:
     * the caller cannot tell the two apart (send-transfer.md Rule 7, Q11).
     */
    fun get(
        id: TransferId,
        customer: CustomerId,
    ): Transfer?
}
