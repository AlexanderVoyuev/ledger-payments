package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId

/** Each call is stored when it returns, unless the caller has a transaction of its own. */
interface ReversalRepository {
    /**
     * Commit it before the ledger is asked, so that a crash in between does not lose the request.
     *
     * @return false when another reversal of the transfer is under way or done. Then nothing is stored.
     */
    fun add(reversal: Reversal): Boolean

    /** Stores what became of a reversal that is still pending. Fails if it is not: an outcome never changes. */
    fun update(reversal: Reversal)

    /** The reversal as it is now. Nobody else can decide it until the caller's transaction ends. */
    fun findForUpdate(id: ReversalId): Reversal

    /** Every reversal of the transfer that was asked for, whatever became of it, oldest first. */
    fun findByTransfer(transfer: TransferId): List<Reversal>
}
