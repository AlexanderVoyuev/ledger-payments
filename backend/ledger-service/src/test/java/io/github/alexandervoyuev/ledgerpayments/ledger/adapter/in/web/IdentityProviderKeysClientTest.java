package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.RequestEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

class IdentityProviderKeysClientTest {

	/**
	 * Spring asks for the keys again every 5 minutes. Anna's token may be younger than that, and she is served as usual
	 * (sign-in.md Rule 7).
	 */
	@Test
	void goesOnWithTheLastKeysWhileTheIdentityProviderIsDown() throws Exception {
		String annasKey = new JWKSet(new RSAKeyGenerator(2048).keyID("the-key-of-annas-token").generate().toPublicJWK())
			.toString();
		HttpServer identityProvider = identityProviderWithKeys(annasKey);
		RequestEntity<Void> keys = RequestEntity
			.get(URI.create("http://localhost:" + identityProvider.getAddress().getPort() + "/certs")).build();
		IdentityProviderKeysClient client = new IdentityProviderKeysClient(new SimpleClientHttpRequestFactory());
		client.exchange(keys, String.class);

		identityProvider.stop(0);

		assertThat(client.exchange(keys, String.class).getBody()).isEqualTo(annasKey);
	}

	/**
	 * The identity provider changed its key and went down before we saw the new one. Nobody knows whether the token is good,
	 * so it is not refused as a bad one, which would be a {@code BadJwtException} and a 401 (sign-in.md Q10).
	 */
	@Test
	void cannotCheckATokenSignedWithAKeyItHasNotSeenWhileTheIdentityProviderIsDown() throws Exception {
		RSAKey oldKey = new RSAKeyGenerator(2048).keyID("old").generate();
		RSAKey newKey = new RSAKeyGenerator(2048).keyID("new").generate();
		HttpServer identityProvider = identityProviderWithKeys(new JWKSet(oldKey.toPublicJWK()).toString());
		JwtDecoder decoder = decoderThatAsks(identityProvider);
		assertThat(decoder.decode(annasTokenSignedWith(oldKey)).getSubject()).isEqualTo("anna");

		identityProvider.stop(0);

		assertThatThrownBy(() -> decoder.decode(annasTokenSignedWith(newKey))).isExactlyInstanceOf(JwtException.class)
			.hasMessageContaining("its last keys do not include this one");
	}

	/** A proxy in front of an identity provider that is down may answer for it, and with 200 (sign-in.md Rule 7). */
	@Test
	void goesOnWithTheLastKeysWhileAMaintenancePageAnswersForTheIdentityProvider() throws Exception {
		String annasKey = new JWKSet(new RSAKeyGenerator(2048).keyID("the-key-of-annas-token").generate().toPublicJWK())
			.toString();
		HttpServer identityProvider = identityProviderWithKeys(annasKey);
		try {
			RequestEntity<Void> keys = RequestEntity
				.get(URI.create("http://localhost:" + identityProvider.getAddress().getPort() + "/certs")).build();
			IdentityProviderKeysClient client = new IdentityProviderKeysClient(new SimpleClientHttpRequestFactory());
			client.exchange(keys, String.class);

			identityProvider.removeContext("/certs");
			identityProvider.createContext("/certs", answer("<html><body>Back soon</body></html>"));

			assertThat(client.exchange(keys, String.class).getBody()).isEqualTo(annasKey);
		}
		finally {
			identityProvider.stop(0);
		}
	}

	/** It answers, but with no key that can be used: that is an answer without keys as well (sign-in.md Q18). */
	@ParameterizedTest
	@ValueSource(strings = { """
			{"keys": []}""", """
			{"keys": [{}]}""", """
			{"keys": [{"kty": "a-kind-nobody-knows", "kid": "new"}]}""" })
	void goesOnWithTheLastKeysWhenTheAnswerHasNoKeyThatCanBeUsed(String answer) throws Exception {
		String annasKey = new JWKSet(new RSAKeyGenerator(2048).keyID("the-key-of-annas-token").generate().toPublicJWK())
			.toString();
		HttpServer identityProvider = identityProviderWithKeys(annasKey);
		try {
			RequestEntity<Void> keys = RequestEntity
				.get(URI.create("http://localhost:" + identityProvider.getAddress().getPort() + "/certs")).build();
			IdentityProviderKeysClient client = new IdentityProviderKeysClient(new SimpleClientHttpRequestFactory());
			client.exchange(keys, String.class);

			identityProvider.removeContext("/certs");
			identityProvider.createContext("/certs", answer(answer));

			assertThat(client.exchange(keys, String.class).getBody()).isEqualTo(annasKey);
		}
		finally {
			identityProvider.stop(0);
		}
	}

	/**
	 * Right after a start there are no last keys. If everyone who waits asks in turn, the waits add up to more than the
	 * gateway's 2 seconds for a service, and Anna is not told to try again later (sign-in.md Rule 7, Q10).
	 */
	@Test
	void asksOnceForEveryoneWhoWaitsWhenItNeverGotAnyKeys() throws Exception {
		AtomicInteger asked = new AtomicInteger();
		HttpServer identityProvider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		identityProvider.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		// Like a paused one, it takes the request and never answers.
		identityProvider.createContext("/certs", exchange -> asked.incrementAndGet());
		identityProvider.start();
		JwtDecoder decoder = decoderThatAsks(identityProvider);
		String token = annasTokenSignedWith(new RSAKeyGenerator(2048).keyID("a-key").generate());

		try (ExecutorService customers = Executors.newFixedThreadPool(5)) {
			List<Future<Jwt>> answers = customers.invokeAll(Collections.nCopies(5, () -> decoder.decode(token)));

			assertThat(answers).allSatisfy(answer -> assertThatThrownBy(answer::get).cause()
				.isExactlyInstanceOf(JwtException.class));
			assertThat(asked).hasValue(1);
		}
		finally {
			identityProvider.stop(0);
		}
	}

	/**
	 * For a token with an unseen key, when the last keys are older than 5 minutes, the library asks twice in a row. Two waits
	 * are more than the gateway's 2 seconds for a service (sign-in.md Rule 7, Q10).
	 */
	@Test
	void waitsOnceWhenItIsAskedTwiceInARowWhileTheIdentityProviderIsDown() throws Exception {
		String annasKey = new JWKSet(new RSAKeyGenerator(2048).keyID("the-key-of-annas-token").generate().toPublicJWK())
			.toString();
		HttpServer identityProvider = identityProviderWithKeys(annasKey);
		try {
			RequestEntity<Void> keys = RequestEntity
				.get(URI.create("http://localhost:" + identityProvider.getAddress().getPort() + "/certs")).build();
			SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
			requests.setReadTimeout(Duration.ofMillis(500));
			IdentityProviderKeysClient client = new IdentityProviderKeysClient(requests);
			client.exchange(keys, String.class);

			AtomicInteger asked = new AtomicInteger();
			identityProvider.removeContext("/certs");
			// Like a paused one, it takes the request and never answers.
			identityProvider.createContext("/certs", exchange -> asked.incrementAndGet());

			assertThat(client.exchange(keys, String.class).getBody()).isEqualTo(annasKey);
			assertThat(client.exchange(keys, String.class).getBody()).isEqualTo(annasKey);
			assertThat(asked).hasValue(1);
		}
		finally {
			identityProvider.stop(0);
		}
	}

	/** As the service sets it up. */
	private static JwtDecoder decoderThatAsks(HttpServer identityProvider) {
		NimbusJwtDecoder.JwkSetUriJwtDecoderBuilder builder = NimbusJwtDecoder
			.withJwkSetUri("http://localhost:" + identityProvider.getAddress().getPort() + "/certs");
		new SecurityConfiguration().shortWaitForKeys(Duration.ofMillis(500), Duration.ofSeconds(1)).customize(builder);
		return builder.build();
	}

	private static String annasTokenSignedWith(RSAKey key) throws JOSEException {
		SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
				new JWTClaimsSet.Builder().subject("anna").expirationTime(Date.from(Instant.now().plusSeconds(300))).build());
		token.sign(new RSASSASigner(key));
		return token.serialize();
	}

	private static HttpServer identityProviderWithKeys(String keys) throws IOException {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/certs", answer(keys));
		server.start();
		return server;
	}

	private static HttpHandler answer(String text) {
		return exchange -> {
			byte[] body = text.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		};
	}

}
