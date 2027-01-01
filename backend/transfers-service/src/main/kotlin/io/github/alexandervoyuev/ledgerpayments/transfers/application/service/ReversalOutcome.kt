package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferEventPublisher
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Stores what became of a reversal. A class of its own, as [TransferIntake] is, because no transaction may be open
 * while the ledger is asked.
 */
@Service
internal class ReversalOutcome(
    private val reversals: ReversalRepository,
    private val transfers: TransferRepository,
    private val events: TransferEventPublisher,
) {
    /**
     * Stores what the ledger's [answer] makes of the [pending] reversal of [transfer], unless it was decided meanwhile:
     * an officer's request and the recovery job can ask about it at the same time (reverse-transfer.md Q12).
     *
     * @return the reversal as it is stored now, which is the outcome that was stored first
     */
    @Transactional
    fun decide(
        pending: Reversal,
        transfer: Transfer,
        answer: ReversalResult,
    ): Reversal {
        val stored = reversals.findForUpdate(pending.id)
        if (stored.state != ReversalState.Pending) {
            check(answer !is ReversalResult.Reversed || stored.state == ReversalState.Done) {
                "The ledger has reversed transfer ${transfer.id.value}, but the reversal is stored as ${stored.state}"
            }
            return stored
        }
        val answered = pending.answeredWith(answer)
        when (answer) {
            is ReversalResult.Reversed -> store(answered, transfer, answer.at)
            is ReversalResult.Refused -> reversals.update(answered)
            ReversalResult.Unknown -> Unit
        }
        return answered
    }

    /**
     * The ledger has given the money back, [at] this time: the reversal is done, its [transfer] reversed and the event
     * of it stored, or none of them.
     */
    @Transactional
    fun store(
        reversal: Reversal,
        transfer: Transfer,
        at: Instant,
    ) {
        val reversed = transfer.reverse(at)
        reversals.update(reversal)
        transfers.update(reversed)
        events.publish(reversed, at)
    }
}
