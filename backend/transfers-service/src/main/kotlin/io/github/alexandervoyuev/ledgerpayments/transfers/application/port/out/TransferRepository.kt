package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId

/** Each call is stored when it returns, unless the caller has a transaction of its own. */
interface TransferRepository {
    fun add(transfer: Transfer)

    /**
     * Stores the new state of a transfer that is not decided yet. Fails if it is: an outcome never changes, except that
     * a completed transfer, and no other, can be reversed.
     */
    fun update(transfer: Transfer)

    /** The transfer as it is now, whoever sent it. */
    fun findById(id: TransferId): Transfer?

    /** The transfer as it is now. Nobody else can change it until the caller's transaction ends. */
    fun findForUpdate(id: TransferId): Transfer
}
