package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import java.time.Duration

/**
 * How long a customer or a bank officer waits for the ledger: with a new request for everything it asks the ledger
 * (send-transfer.md Q16), and with a retry for the first request, which is still being answered (send-transfer.md Q17,
 * reverse-transfer.md Q11).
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
