package io.github.alexandervoyuev.ledgerpayments.transfers

import org.awaitility.Awaitility.await
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

/**
 * The identity provider with the setup that Docker Compose gives it, `backend/keycloak/ledger-payments-realm.json`
 * (sign-in.md Q1), for the tests that sign in for real. The others use [TestTokens].
 */
@TestConfiguration(proxyBeanMethods = false)
class KeycloakTestcontainersConfiguration {
    /** The second attempt is for Podman, as in [TestcontainersConfiguration]. */
    @Bean
    fun keycloakContainer(): KeycloakContainer = KeycloakContainer().withStartupAttempts(2)

    @Bean
    fun identityProvider(keycloak: KeycloakContainer) =
        DynamicPropertyRegistrar {
            it.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", keycloak::realmUrl)
        }

    /** Also does what the bank's operator does. The Keycloak of Docker Compose has no admin, so only a test can. */
    class KeycloakContainer : GenericContainer<KeycloakContainer>(IMAGE) {
        init {
            withCommand("start-dev", "--import-realm")
            withExposedPorts(PORT)
            withEnv(mapOf("KC_BOOTSTRAP_ADMIN_USERNAME" to "admin", "KC_BOOTSTRAP_ADMIN_PASSWORD" to "admin"))
            waitingFor(Wait.forHttp("/realms/master").forPort(PORT).withStartupTimeout(Duration.ofMinutes(2)))
            withCopyFileToContainer(
                MountableFile.forHostPath(SETUP.resolve("ledger-payments-realm.json")),
                "/opt/keycloak/data/import/ledger-payments-realm.json",
            )
            withCopyFileToContainer(
                MountableFile.forHostPath(SETUP.resolve("themes/ledger-payments")),
                "/opt/keycloak/themes/ledger-payments",
            )
        }

        /** Where the bank's customers, officers and services are kept; also the issuer that their tokens name. */
        fun realmUrl() = "${address()}/realms/ledger-payments"

        private fun address() = "http://$host:${getMappedPort(PORT)}"

        /** From now on, each token of [service] is valid for this long. */
        fun limitTokensOf(
            service: String,
            validFor: Duration,
        ) {
            val found = asAdmin("GET", "/clients?clientId=$service").single() as ObjectNode
            found.withObject("/attributes").put("access.token.lifespan", validFor.toSeconds().toString())
            asAdmin("PUT", "/clients/${found.required("id").asString()}", found.toString())
        }

        /** Paused, it keeps its port, unlike after a restart: it answers nobody until [comeBack]. */
        fun goDown() = setPaused(true)

        /** Does nothing if it is not down. */
        fun comeBack() = setPaused(false)

        /** Tries again until it is so: Podman closes an idle connection, and the next command on it fails. */
        private fun setPaused(paused: Boolean) {
            fun isPaused() =
                dockerClient
                    .inspectContainerCmd(containerId)
                    .exec()
                    .state.paused
            await()
                .atMost(Duration.ofSeconds(10))
                .pollDelay(Duration.ZERO)
                .ignoreExceptions()
                .until {
                    if (isPaused() != paused) {
                        if (paused) {
                            dockerClient.pauseContainerCmd(containerId).exec()
                        } else {
                            dockerClient.unpauseContainerCmd(containerId).exec()
                        }
                    }
                    isPaused() == paused
                }
        }

        private fun asAdmin(
            method: String,
            path: String,
            body: String = "",
        ): JsonNode {
            val signIn =
                HttpRequest
                    .newBuilder(URI.create("${address()}/realms/master/protocol/openid-connect/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(
                        HttpRequest.BodyPublishers.ofString(
                            "grant_type=password&client_id=admin-cli&username=admin&password=admin",
                        ),
                    )
            val token = send(signIn).required("access_token").asString()
            return send(
                HttpRequest
                    .newBuilder(URI.create("${address()}/admin/realms/ledger-payments$path"))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body)),
            )
        }

        private fun send(request: HttpRequest.Builder): JsonNode =
            HttpClient.newHttpClient().use { client ->
                val response = client.send(request.build(), HttpResponse.BodyHandlers.ofString())
                check(response.statusCode() in 200..299) {
                    "Keycloak answered ${response.statusCode()} ${response.body()}"
                }
                JSON.readTree(response.body().ifEmpty { "{}" })
            }

        private companion object {
            val IMAGE: DockerImageName = DockerImageName.parse("quay.io/keycloak/keycloak:26.8.4")
            const val PORT = 8080
            val SETUP: Path = Path.of("..", "keycloak")
            val JSON = JsonMapper()
        }
    }
}
