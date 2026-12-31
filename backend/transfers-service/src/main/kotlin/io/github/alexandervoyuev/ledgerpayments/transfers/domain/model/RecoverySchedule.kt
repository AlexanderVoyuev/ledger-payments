package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Duration

/**
 * When the ledger is asked again about a transfer it has not answered for (send-transfer.md Q10, ADR 7), or about a
 * pending reversal, in the same way (reverse-transfer.md Rule 6).
 */
object RecoverySchedule {
    /** After its creation. Longer than the request of a customer or an officer may wait for the ledger (Q16). */
    val PENDING_DUE_AFTER: Duration = Duration.ofSeconds(5)

    /** After its creation. Only a crash leaves a transfer REQUESTED this long. */
    val REQUESTED_DUE_AFTER: Duration = Duration.ofMinutes(1)

    /** The pauses after the first attempts, in this order. Every later one is [LONGEST_PAUSE]. */
    val FIRST_PAUSES: List<Duration> = listOf(10L, 20L, 40L).map(Duration::ofSeconds)

    val LONGEST_PAUSE: Duration = Duration.ofMinutes(1)

    /** After its creation. Then a bank officer is told, and the ledger is still asked. */
    val ALERT_AFTER: Duration = Duration.ofHours(1)
}
