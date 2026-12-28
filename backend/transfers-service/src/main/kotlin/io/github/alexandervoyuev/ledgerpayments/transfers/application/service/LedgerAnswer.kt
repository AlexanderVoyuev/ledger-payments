package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer

/** What becomes of this transfer when the ledger, asked to book it, gives this [answer] (send-transfer.md Rule 6). */
internal fun Transfer.answeredWith(answer: BookingResult): Transfer =
    when (answer) {
        BookingResult.Booked -> complete()
        is BookingResult.Refused -> reject(answer.reason)
        BookingResult.Unknown -> awaitLedger()
    }
