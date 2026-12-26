package io.github.alexandervoyuev.ledgerpayments.ledger;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class })
@SpringBootTest
class LedgerServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
