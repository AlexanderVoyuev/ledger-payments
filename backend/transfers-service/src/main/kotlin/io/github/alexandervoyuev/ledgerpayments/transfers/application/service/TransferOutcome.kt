package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferEventPublisher
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * Stores what became of a transfer. A class of its own, as [ReversalOutcome] is, because no transaction may be open
 * while the ledger is asked.
 */
@Service
internal class TransferOutcome(
    private val transfers: TransferRepository,
    private val events: TransferEventPublisher,
    private val clock: Clock,
) {
    /**
     * Stores what the ledger's [answer] makes of the transfer, unless it was decided meanwhile: a customer's request
     * and the recovery job can ask about it at the same time (publish-transfer-events.md Rule 1).
     *
     * @return the transfer as it is stored now, with the outcome that was stored first
     */
    @Transactional
    fun decide(
        id: TransferId,
        answer: BookingResult,
    ): Transfer {
        val stored = transfers.findForUpdate(id)
        return when (stored.state) {
            TransferState.Requested, TransferState.Pending -> {
                stored.answeredWith(answer).also { store(it, answer) }
            }

            TransferState.Completed, is TransferState.Reversed -> {
                stored
            }

            is TransferState.Rejected -> {
                check(answer !is BookingResult.Booked) {
                    "The ledger has booked transfer ${id.value}, but it is stored as ${stored.state}"
                }
                stored
            }
        }
    }

    /**
     * With its event, both or neither. While nobody knows the outcome, there is nothing to tell (Q1). The ledger books
     * nothing when it refuses, so the time is then the service's own, as precise as the others in an event.
     */
    private fun store(
        answered: Transfer,
        answer: BookingResult,
    ) {
        transfers.update(answered)
        when (answer) {
            is BookingResult.Booked -> events.publish(answered, answer.at)
            is BookingResult.Refused -> events.publish(answered, clock.instant().truncatedTo(ChronoUnit.MICROS))
            BookingResult.Unknown -> Unit
        }
    }
}
