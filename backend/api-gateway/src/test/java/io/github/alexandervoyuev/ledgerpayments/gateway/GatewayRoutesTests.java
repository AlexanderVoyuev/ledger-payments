package io.github.alexandervoyuev.ledgerpayments.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.config.RouteProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Runs the gateway against stub services that answer with their own name and the path they received. Every request is signed
 * in; {@code SignInIT} covers those that are not.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayRoutesTests {

	private static final HttpServer LEDGER = stub("ledger");
	private static final HttpServer TRANSFERS = stub("transfers");

	private final HttpClient client = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@DynamicPropertySource
	static void serviceUrls(DynamicPropertyRegistry registry) {
		registry.add("gateway.ledger-service-url", () -> url(LEDGER));
		registry.add("gateway.transfers-service-url", () -> url(TRANSFERS));
	}

	@AfterAll
	static void stopStubs() {
		LEDGER.stop(0);
		TRANSFERS.stop(0);
	}

	@ParameterizedTest
	@CsvSource({
			"/api/v1/accounts, ledger",
			"/api/v1/accounts/42/postings, ledger",
			"/api/v1/transfers, transfers",
			"/api/v1/transfers/42, transfers"
	})
	void routesPublicPathsToTheOwningService(String path, String service) throws Exception {
		HttpResponse<String> response = get(path);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(service + " " + path);
	}

	@ParameterizedTest
	@ValueSource(strings = {"/internal/bookings", "/internal/accounts/42", "/api/v1/internal/bookings"})
	void doesNotRouteInternalPaths(String path) throws Exception {
		assertThat(get(path).statusCode()).isEqualTo(404);
	}

	/** The token check covers /api/v1 only, so a route anywhere else would be open to everyone. */
	@Test
	void hasNoRouteOutsideTheAddressesThatNeedASignIn(@Autowired GatewayMvcProperties gateway) {
		assertThat(gateway.getRoutes()).extracting(RouteProperties::getId).containsExactly("accounts", "transfers");
		assertThat(gateway.getRoutes()).allSatisfy(route -> assertThat(route.getPredicates())
				.filteredOn(predicate -> predicate.getName().equals("Path"))
				.singleElement()
				.satisfies(path -> assertThat(path.getArgs().values())
						.isNotEmpty()
						.allSatisfy(address -> assertThat(address).startsWith("/api/v1/"))));
	}

	@Test
	void givesUpOnAServiceThatDoesNotAnswer() throws Exception {
		long start = System.nanoTime();

		HttpResponse<String> response = get("/api/v1/accounts/slow");

		assertThat(response.statusCode()).isGreaterThanOrEqualTo(500);
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
	}

	private HttpResponse<String> get(String path) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.header("Authorization", "Bearer a-valid-token")
				.build();
		return client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	/** Routing does not depend on who signed the token, so no identity provider runs here. */
	@TestConfiguration(proxyBeanMethods = false)
	static class EveryTokenIsValid {

		@Bean
		JwtDecoder jwtDecoder() {
			return token -> Jwt.withTokenValue(token).header("alg", "none").subject("anna").build();
		}

	}

	private static String url(HttpServer server) {
		return "http://localhost:" + server.getAddress().getPort();
	}

	private static HttpServer stub(String name) {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
			server.createContext("/", exchange -> {
				String path = exchange.getRequestURI().getPath();
				if (path.endsWith("/slow")) {
					sleep(Duration.ofSeconds(6));
				}
				byte[] body = (name + " " + path).getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			server.start();
			return server;
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void sleep(Duration duration) {
		try {
			Thread.sleep(duration);
		}
		catch (InterruptedException _) {
			Thread.currentThread().interrupt();
		}
	}

}
