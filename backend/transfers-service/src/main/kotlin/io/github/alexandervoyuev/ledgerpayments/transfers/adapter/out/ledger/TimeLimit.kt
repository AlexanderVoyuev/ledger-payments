package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.ledger

import java.net.http.HttpTimeoutException
import java.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.toJavaDuration
import kotlin.time.toKotlinDuration

/**
 * The time that several requests to the ledger have together (send-transfer.md Q16). The requests are made deep inside
 * Spring's client, the service's own sign-in among them, so the limit reaches them through the thread.
 */
internal object TimeLimit {
    private val end = ScopedValue.newInstance<TimeMark>()

    fun <T> within(
        limit: Duration,
        ask: () -> T,
    ): T =
        ScopedValue
            .where(end, TimeSource.Monotonic.markNow() + limit.toKotlinDuration())
            .call<T, RuntimeException> { ask() }

    /**
     * How long the next request may take: [longest], or less when the limit ends sooner.
     *
     * @throws HttpTimeoutException when no time is left, as if the request had been sent and not answered
     */
    fun timeFor(longest: Duration): Duration {
        if (!end.isBound) return longest
        val left = -end.get().elapsedNow()
        if (!left.isPositive()) throw HttpTimeoutException("No time is left to ask")
        return minOf(left.toJavaDuration(), longest)
    }
}
