package io.github.alexandervoyuev.ledgerpayments.ledger;

import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Fallback;

@SpringBootApplication
public class LedgerServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(LedgerServiceApplication.class, args);
	}

	/** The service works in UTC. A fallback, so a test can bring a clock it moves forward. */
	@Bean
	@Fallback
	Clock systemClock() {
		return Clock.systemUTC();
	}

}
