package io.github.alexandervoyuev.ledgerpayments.transfers

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

/**
 * Gives the service a clock that tests can move forward, so a test can step past a time limit without waiting. Time
 * still passes as usual between moves. It only ever moves forward, because the tests share one context.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestClock {
    @Bean
    fun clock() = MovableClock()

    class MovableClock : Clock() {
        private val ahead = AtomicReference(Duration.ZERO)

        fun moveForward(duration: Duration) {
            ahead.accumulateAndGet(duration, Duration::plus)
        }

        override fun instant(): Instant = Instant.now().plus(ahead.get())

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = error("The service works in UTC")
    }
}
