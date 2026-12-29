package io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import java.time.Instant

/** The transfers whose outcome nobody knows yet, for the recovery job (send-transfer.md Rule 6). */
interface UnfinishedTransferRepository {
    /**
     * Takes one transfer that is due at [now], and makes it due again later (`RecoverySchedule`). So no other job takes
     * it meanwhile, and it comes back if this one crashes. Null when none is due, or other jobs are taking them.
     */
    fun takeNextDue(now: Instant): Transfer?
}
