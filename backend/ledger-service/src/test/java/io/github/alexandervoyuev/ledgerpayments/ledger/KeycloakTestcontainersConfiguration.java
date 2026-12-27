package io.github.alexandervoyuev.ledgerpayments.ledger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The identity provider with the setup that Docker Compose gives it, {@code backend/keycloak/ledger-payments-realm.json}
 * (sign-in.md Q1), for the tests that sign in for real. The others use {@link TestTokens}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class KeycloakTestcontainersConfiguration {

	@Bean
	KeycloakContainer keycloakContainer() {
		return new KeycloakContainer().withStartupAttempts(TestcontainersConfiguration.START_ATTEMPTS);
	}

	@Bean
	DynamicPropertyRegistrar identityProvider(KeycloakContainer keycloak) {
		return properties -> properties.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", keycloak::realmUrl);
	}

	/** Also does what the bank's operator does. The Keycloak of Docker Compose has no admin, so only a test can. */
	public static class KeycloakContainer extends GenericContainer<KeycloakContainer> {

		private static final Path SETUP = Path.of("..", "keycloak", "ledger-payments-realm.json");

		private static final JsonMapper JSON = new JsonMapper();

		KeycloakContainer() {
			super(DockerImageName.parse("quay.io/keycloak/keycloak:26.8.4"));
			withCommand("start-dev", "--import-realm");
			withExposedPorts(8080);
			withEnv(Map.of("KC_BOOTSTRAP_ADMIN_USERNAME", "admin", "KC_BOOTSTRAP_ADMIN_PASSWORD", "admin"));
			waitingFor(Wait.forHttp("/realms/master").forPort(8080).withStartupTimeout(Duration.ofMinutes(2)));
			withCopyFileToContainer(MountableFile.forHostPath(SETUP),
					"/opt/keycloak/data/import/ledger-payments-realm.json");
		}

		/** Where the bank's customers, officers and services are kept; also the issuer that their tokens name. */
		public String realmUrl() {
			return address() + "/realms/ledger-payments";
		}

		private String address() {
			return "http://" + getHost() + ":" + getMappedPort(8080);
		}

		/** The password that a service signs in with. */
		public String secretOf(String service) {
			return asAdmin("GET", "/ledger-payments/clients/" + idOf(service) + "/client-secret", "").required("value")
				.asString();
		}

		public void giveNewSecretTo(String service) {
			asAdmin("POST", "/ledger-payments/clients/" + idOf(service) + "/client-secret", "");
		}

		/** The person keeps the roles they have. */
		public void giveOfficersRoleTo(String email) {
			String person = asAdmin("GET", "/ledger-payments/users?exact=true&email=" + email, "").required(0)
				.required("id").asString();
			JsonNode role = asAdmin("GET", "/ledger-payments/roles/bank-officer", "");
			asAdmin("POST", "/ledger-payments/users/" + person + "/role-mappings/realm",
					JSON.writeValueAsString(List.of(role)));
		}

		/** Another application whose users sign in here too. Its tokens also say who is asking. */
		public void addApplication(String name, String address) {
			addApplication(name, address, List.of("basic"));
		}

		/** An application of the bank whose customers sign in to read their accounts and nothing else. */
		public void addReadOnlyApplication(String name, String address) {
			addApplication(name, address, List.of("basic", "our-api", "accounts:read"));
		}

		private void addApplication(String name, String address, List<String> scopes) {
			asAdmin("POST", "/ledger-payments/clients", JSON.writeValueAsString(Map.of("clientId", name, "publicClient",
					true, "redirectUris", List.of(address), "defaultClientScopes", scopes)));
		}

		/** Everything is lost: customers, keys and generated ids. Only what the setup file says comes back. */
		public void setUpAgainFromNothing() {
			asAdmin("DELETE", "/ledger-payments", "");
			try {
				asAdmin("POST", "", Files.readString(SETUP));
			}
			catch (IOException ex) {
				throw new UncheckedIOException(ex);
			}
		}

		private String idOf(String service) {
			JsonNode found = asAdmin("GET", "/ledger-payments/clients?clientId=" + service, "");
			if (found.isEmpty()) {
				throw new AssertionError("The identity provider knows no service " + service);
			}
			return found.get(0).required("id").asString();
		}

		private JsonNode asAdmin(String method, String path, String body) {
			String login = "grant_type=password&client_id=admin-cli&username=admin&password=admin";
			String token = send(HttpRequest.newBuilder(URI.create(address() + "/realms/master/protocol/openid-connect/token"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(login))).required("access_token").asString();
			return send(HttpRequest.newBuilder(URI.create(address() + "/admin/realms" + path))
				.header("Authorization", "Bearer " + token)
				.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(body)));
		}

		private static JsonNode send(HttpRequest.Builder request) {
			try (HttpClient client = HttpClient.newHttpClient()) {
				HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() / 100 != 2) {
					throw new AssertionError("Keycloak answered " + response.statusCode() + " " + response.body());
				}
				return JSON.readTree(response.body().isEmpty() ? "{}" : response.body());
			}
			catch (IOException ex) {
				throw new UncheckedIOException(ex);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
		}

	}

}
