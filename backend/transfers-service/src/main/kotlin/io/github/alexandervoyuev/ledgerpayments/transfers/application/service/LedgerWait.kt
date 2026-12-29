package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import java.time.Duration

/**
 * How long a customer waits for the ledger: with a new transfer for everything it asks the ledger (send-transfer.md
 * Q16), and with a retry for the first request, which is still being booked (Q17).
 *
 * @property lookEvery the pause between two looks of a waiting retry
 */
data class LedgerWait(
    val atMost: Duration,
    val lookEvery: Duration,
) {
    init {
        require(lookEvery.isPositive) { "Without a pause, a waiting retry would keep the database busy" }
    }
}
