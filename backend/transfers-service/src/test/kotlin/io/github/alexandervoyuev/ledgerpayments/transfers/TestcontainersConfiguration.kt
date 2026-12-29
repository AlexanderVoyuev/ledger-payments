package io.github.alexandervoyuev.ledgerpayments.transfers

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {
    /**
     * Podman closes a connection that nobody used for about 10 seconds, and Testcontainers finds out only when it
     * starts the next container. The second attempt uses a new connection.
     */
    @Bean
    @ServiceConnection
    fun postgresContainer() = PostgreSQLContainer(DockerImageName.parse("postgres:18")).withStartupAttempts(2)
}
