package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer

/** What becomes of this transfer when the ledger, asked to book it, gives this [answer] (send-transfer.md Rule 6). */
internal fun Transfer.answeredWith(answer: BookingResult): Transfer =
    when (answer) {
        is BookingResult.Booked -> complete()
        is BookingResult.Refused -> reject(answer.reason)
        BookingResult.Unknown -> awaitLedger()
    }

/** What becomes of this pending reversal when the ledger gives this [answer] (reverse-transfer.md Rules 4 and 6). */
internal fun Reversal.answeredWith(answer: ReversalResult): Reversal =
    when (answer) {
        is ReversalResult.Reversed -> complete()
        is ReversalResult.Refused -> refuse(answer.reason)
        ReversalResult.Unknown -> this
    }
