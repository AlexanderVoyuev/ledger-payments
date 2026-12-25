package io.github.alexandervoyuev.ledgerpayments.ledger;

import org.springframework.boot.SpringApplication;

public class TestLedgerServiceApplication {

	public static void main(String[] args) {
		SpringApplication.from(LedgerServiceApplication::main)
			.with(TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class)
			.run(args);
	}

}
