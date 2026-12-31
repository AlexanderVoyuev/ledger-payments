package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import java.time.Instant

/** The reversals whose outcome nobody knows yet, for the recovery job (reverse-transfer.md Rule 6). */
interface UnfinishedReversalRepository {
    /** Takes one reversal that is due at [now], just as [UnfinishedTransferRepository.takeNextDue] takes a transfer. */
    fun takeNextDue(now: Instant): Reversal?
}
