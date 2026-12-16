package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Signs customer tokens with a key pair that exists only for this test run, and gives the service the public key.
 * Stands in for the identity provider until registration is built.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestTokens {

	private static final KeyPair KEYS = generateKeys();

	@Bean
	DynamicPropertyRegistrar tokenVerificationKey() throws IOException {
		Path publicKey = Files.createTempFile("test-token-key", ".pem");
		publicKey.toFile().deleteOnExit();
		Files.writeString(publicKey, "-----BEGIN PUBLIC KEY-----\n"
				+ Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded())
				+ "\n-----END PUBLIC KEY-----\n");
		return registry -> registry.add("spring.security.oauth2.resourceserver.jwt.public-key-location",
				() -> publicKey.toUri().toString());
	}

	static String tokenFor(String customerId) {
		long now = Instant.now().getEpochSecond();
		String unsigned = encode("""
				{"alg":"RS256","typ":"JWT"}""") + "." + encode("""
				{"sub":"%s","scope":"accounts:read accounts:write","iat":%d,"exp":%d}""".formatted(customerId, now, now + 3600));
		try {
			Signature signature = Signature.getInstance("SHA256withRSA");
			signature.initSign(KEYS.getPrivate());
			signature.update(unsigned.getBytes(StandardCharsets.UTF_8));
			return unsigned + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static String encode(String json) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
	}

	private static KeyPair generateKeys() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
