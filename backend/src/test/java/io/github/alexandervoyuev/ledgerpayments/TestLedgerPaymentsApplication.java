package io.github.alexandervoyuev.ledgerpayments;

import org.springframework.boot.SpringApplication;

public class TestLedgerPaymentsApplication {

	public static void main(String[] args) {
		SpringApplication.from(LedgerPaymentsApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
