package io.github.alexandervoyuev.ledgerpayments.ledger;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Signs customer tokens with a key pair that exists only for this test run, and gives the service a decoder that
 * checks them with the public key.
 * For tests that need no real sign-in, or a token the identity provider would never issue, such as one signed by someone
 * else. {@code SignInIT} signs in at the real identity provider.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestTokens {

	private static final KeyPair KEYS = generateKeys();

	/** Stands in for an identity provider the service does not trust. */
	private static final KeyPair OTHER_KEYS = generateKeys();

	@Bean
	JwtDecoder jwtDecoder() {
		return NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
	}

	/** For a copy of the service in a process of its own, which cannot use the decoder above. */
	public static String publicKeyAsPem() {
		return "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded())
				+ "\n-----END PUBLIC KEY-----\n";
	}

	private static final String READ_AND_WRITE = "accounts:read accounts:write";

	public static String tokenFor(String customerId) {
		return sign(customerId, READ_AND_WRITE, Instant.now(), KEYS.getPrivate());
	}

	/** Valid, but may only read accounts, as a statement viewer would. */
	public static String readOnlyTokenFor(String customerId) {
		return sign(customerId, "accounts:read", Instant.now(), KEYS.getPrivate());
	}

	/** Valid, but may only use transfers: it carries no permission to read accounts. */
	public static String transfersOnlyTokenFor(String customerId) {
		return sign(customerId, "transfers:read transfers:write", Instant.now(), KEYS.getPrivate());
	}

	/** Issued two hours ago, so it expired an hour ago. */
	public static String expiredTokenFor(String customerId) {
		return sign(customerId, READ_AND_WRITE, Instant.now().minusSeconds(7200), KEYS.getPrivate());
	}

	public static String tokenSignedByAnotherKeyFor(String customerId) {
		return sign(customerId, READ_AND_WRITE, Instant.now(), OTHER_KEYS.getPrivate());
	}

	/**
	 * A service signed in as itself, with the permission to book: {@code sub} names the service, not a customer
	 * ({@code book-journal-entry.md} Q11).
	 */
	public static String serviceTokenFor(String service) {
		return sign(service, "ledger:book", Instant.now(), KEYS.getPrivate());
	}

	/** A bank officer, who may book between SETTLEMENT and a customer account ({@code book-journal-entry.md} Q12). */
	public static String officerTokenFor(String officerId) {
		return sign(officerId, "ledger:admin", Instant.now(), KEYS.getPrivate());
	}

	/**
	 * A misconfigured identity that carries both the permission to book and the officer's permission
	 * ({@code book-journal-entry.md} Q17).
	 */
	public static String serviceAndOfficerTokenFor(String subject) {
		return sign(subject, "ledger:book ledger:admin", Instant.now(), KEYS.getPrivate());
	}

	/** Validly signed, but without the {@code sub} claim that names the customer. */
	public static String tokenWithoutCustomerId() {
		return sign(null, READ_AND_WRITE, Instant.now(), KEYS.getPrivate());
	}

	/** Leaves out the {@code sub} claim when {@code customerId} is null. */
	private static String sign(String customerId, String scope, Instant issuedAt, PrivateKey key) {
		long iat = issuedAt.getEpochSecond();
		String subject = customerId == null ? "" : """
				"sub":"%s",""".formatted(customerId);
		String unsigned = encode("""
				{"alg":"RS256","typ":"JWT"}""") + "." + encode("""
				{%s"aud":"ledger-payments","scope":"%s","iat":%d,"exp":%d}""".formatted(subject, scope, iat, iat + 3600));
		try {
			Signature signature = Signature.getInstance("SHA256withRSA");
			signature.initSign(key);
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
