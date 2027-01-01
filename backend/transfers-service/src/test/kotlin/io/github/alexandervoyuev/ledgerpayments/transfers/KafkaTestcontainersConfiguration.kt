package io.github.alexandervoyuev.ledgerpayments.transfers

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.utility.DockerImageName

/**
 * Kafka in KRaft mode, for every test that starts the whole service, and with it the outbox relay. Apart from
 * [TestcontainersConfiguration], so that repository tests do not start a broker they never use.
 */
@TestConfiguration(proxyBeanMethods = false)
class KafkaTestcontainersConfiguration {
    /** Two attempts, for the same reason as the database's. */
    @Bean
    @ServiceConnection
    fun kafkaContainer() = KafkaContainer(DockerImageName.parse("apache/kafka-native:4.4.0")).withStartupAttempts(2)
}
