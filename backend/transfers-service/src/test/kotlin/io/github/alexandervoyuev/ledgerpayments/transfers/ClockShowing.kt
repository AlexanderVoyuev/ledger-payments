package io.github.alexandervoyuev.ledgerpayments.transfers

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Shows whatever [time] the test wants it to show, asked anew at every look. */
class ClockShowing(
    private val time: () -> Instant,
) : Clock() {
    override fun instant(): Instant = time()

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = error("The service works in UTC")
}
