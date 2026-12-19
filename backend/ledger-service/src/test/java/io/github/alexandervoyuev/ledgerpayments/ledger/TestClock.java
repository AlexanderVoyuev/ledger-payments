package io.github.alexandervoyuev.ledgerpayments.ledger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Gives the service a clock that tests can move forward, so a test can step past a time limit without waiting. Time
 * still passes as usual between moves. It only ever moves forward, because the tests share one context.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestClock {

	@Bean
	MovableClock clock() {
		return new MovableClock();
	}

	public static final class MovableClock extends Clock {

		private final AtomicReference<Duration> ahead = new AtomicReference<>(Duration.ZERO);

		public void moveForward(Duration duration) {
			ahead.accumulateAndGet(duration, Duration::plus);
		}

		@Override
		public Instant instant() {
			return Instant.now().plus(ahead.get());
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			throw new UnsupportedOperationException("The service works in UTC");
		}

	}

}
