package io.github.alexandervoyuev.ledgerpayments.gateway;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.util.Base64;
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
 * (sign-in.md Q1).
 */
@TestConfiguration(proxyBeanMethods = false)
public class KeycloakTestcontainersConfiguration {

	/** Podman may drop an idle connection between two containers; a second attempt opens a new one. */
	private static final int START_ATTEMPTS = 3;

	@Bean
	KeycloakContainer keycloakContainer() {
		return new KeycloakContainer().withStartupAttempts(START_ATTEMPTS);
	}

	@Bean
	DynamicPropertyRegistrar identityProvider(KeycloakContainer keycloak) {
		return properties -> properties.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", keycloak::realmUrl);
	}

	/** Also does what the bank's operator does. The Keycloak of Docker Compose has no admin, so only a test can. */
	public static class KeycloakContainer extends GenericContainer<KeycloakContainer> {

		private static final JsonMapper JSON = new JsonMapper();

		KeycloakContainer() {
			super(DockerImageName.parse("quay.io/keycloak/keycloak:26.8.4"));
			withCommand("start-dev", "--import-realm");
			withExposedPorts(8080);
			withEnv(Map.of("KC_BOOTSTRAP_ADMIN_USERNAME", "admin", "KC_BOOTSTRAP_ADMIN_PASSWORD", "admin"));
			waitingFor(Wait.forHttp("/realms/master").forPort(8080).withStartupTimeout(Duration.ofMinutes(2)));
			withCopyFileToContainer(
					MountableFile.forHostPath(Path.of("..", "keycloak", "ledger-payments-realm.json")),
					"/opt/keycloak/data/import/ledger-payments-realm.json");
			withCopyFileToContainer(
					MountableFile.forHostPath(Path.of("..", "keycloak", "themes", "ledger-payments")),
					"/opt/keycloak/themes/ledger-payments");
		}

		/** Where the bank's customers, officers and services are kept; also the issuer that their tokens name. */
		public String realmUrl() {
			return address() + "/realms/ledger-payments";
		}

		private String address() {
			return "http://" + getHost() + ":" + getMappedPort(8080);
		}

		/** Another application whose users sign in here too. Its tokens also say who is asking. */
		public void addApplication(String name, String address) {
			asAdmin("POST", "/clients", Map.of("clientId", name, "publicClient", true, "redirectUris", List.of(address),
					"defaultClientScopes", List.of("basic")));
		}

		/** From now on, new tokens are signed with a new key. The old key stays valid for the tokens it signed. */
		public void startSigningWithANewKey() {
			addKey("rsa-generated", Map.of("priority", List.of("200")));
		}

		/** Publishes this key next to the provider's own, which goes on signing. Returns the key's id. */
		public String publish(KeyPair key) {
			String privateKey = "-----BEGIN PRIVATE KEY-----\n"
					+ Base64.getMimeEncoder().encodeToString(key.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
			addKey("rsa", Map.of("priority", List.of("0"), "privateKey", List.of(privateKey)));
			String publicKey = Base64.getEncoder().encodeToString(key.getPublic().getEncoded());
			return asAdmin("GET", "/keys", Map.of()).required("keys").valueStream()
				.filter(published -> published.path("publicKey").asString("").equals(publicKey))
				.findFirst().orElseThrow().required("kid").asString();
		}

		/** Paused, it keeps its port, unlike after a restart: it answers nobody until it goes on. */
		public void whileDown(Runnable work) {
			try {
				setPaused(true);
				work.run();
			}
			finally {
				setPaused(false);
			}
		}

		/** Tries again until it is so: Podman closes an idle connection, and the next command on it fails. */
		private void setPaused(boolean paused) {
			String id = getContainerId();
			await().atMost(Duration.ofSeconds(10)).ignoreExceptions().until(() -> {
				if (getDockerClient().inspectContainerCmd(id).exec().getState().getPaused() != paused) {
					(paused ? getDockerClient().pauseContainerCmd(id) : getDockerClient().unpauseContainerCmd(id)).exec();
				}
				return getDockerClient().inspectContainerCmd(id).exec().getState().getPaused() == paused;
			});
		}

		private void addKey(String kind, Map<String, List<String>> config) {
			asAdmin("POST", "/components", Map.of("name", kind, "providerId", kind, "providerType",
					"org.keycloak.keys.KeyProvider", "config", config));
		}

		private JsonNode asAdmin(String method, String path, Map<String, ?> body) {
			String login = "grant_type=password&client_id=admin-cli&username=admin&password=admin";
			String token = send(HttpRequest.newBuilder(URI.create(address() + "/realms/master/protocol/openid-connect/token"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(login))).required("access_token").asString();
			return send(HttpRequest.newBuilder(URI.create(address() + "/admin/realms/ledger-payments" + path))
				.header("Authorization", "Bearer " + token)
				.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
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
