package io.github.alexandervoyuev.ledgerpayments.ledger;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Kafka in KRaft mode, for every test that starts the whole service, and with it the outbox relay. Apart from
 * {@link TestcontainersConfiguration}, so that repository tests do not start a broker they never use.
 */
@TestConfiguration(proxyBeanMethods = false)
public class KafkaTestcontainersConfiguration {

	@Bean
	@ServiceConnection
	KafkaContainer kafkaContainer() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka-native:4.4.0"))
			.withStartupAttempts(TestcontainersConfiguration.START_ATTEMPTS);
	}

}
