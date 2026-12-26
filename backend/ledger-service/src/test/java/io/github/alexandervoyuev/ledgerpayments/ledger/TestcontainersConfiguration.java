package io.github.alexandervoyuev.ledgerpayments.ledger;

import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * PostgreSQL with the two roles of {@code backend/postgres/init.sql}: Flyway migrates as the container's own user, which
 * stands in for the owner, and the service connects as the restricted {@code ledger_app}, so the database's safeguards
 * apply to it in every test.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	/**
	 * Podman closes a connection that was idle between two containers, and the next start then fails before it reaches
	 * Podman. A second attempt opens a new connection.
	 */
	static final int START_ATTEMPTS = 3;

	@Bean
	@ServiceConnection(type = FlywayConnectionDetails.class)
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:18")).withInitScript("ledger-app-role.sql")
			.withStartupAttempts(START_ATTEMPTS);
	}

	/** Dynamic test properties, so {@code @DataJpaTest} keeps this database instead of looking for an embedded one. */
	@Bean
	DynamicPropertyRegistrar ledgerAppConnection(PostgreSQLContainer postgres) {
		return properties -> {
			properties.add("spring.datasource.url", postgres::getJdbcUrl);
			properties.add("spring.datasource.username", () -> "ledger_app");
			properties.add("spring.datasource.password", () -> "ledger_app");
		};
	}

}
