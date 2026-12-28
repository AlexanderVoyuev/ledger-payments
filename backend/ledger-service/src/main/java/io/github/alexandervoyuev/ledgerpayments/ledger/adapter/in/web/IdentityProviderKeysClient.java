package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import com.nimbusds.jose.RemoteKeySourceException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSetCacheRefreshEvaluator;
import com.nimbusds.jose.jwk.source.JWKSetSource;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import java.net.URI;
import java.security.Key;
import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Asks the identity provider for its keys, and goes on with the last ones while it is down. The cache in front forgets
 * them after 5 minutes, but Anna's token may still be valid then (sign-in.md Rule 7). There is no time limit: after a
 * quiet hour the last keys are an hour old, and her token is not.
 */
class IdentityProviderKeysClient implements JWKSetSource<SecurityContext> {

	private static final Logger log = LoggerFactory.getLogger(IdentityProviderKeysClient.class);

	/** Long enough for everyone who waited for the same answer, and too short to notice once the keys are back. */
	private static final Duration SHARED_FAILURE = Duration.ofMillis(100);

	private final RestClient client;

	private final String address;

	private volatile JWKSet lastKeys;

	/** By {@link System#nanoTime()}, which does not jump when the clock is set. */
	private volatile long failedAt = System.nanoTime() - SHARED_FAILURE.toNanos();

	private volatile boolean down;

	IdentityProviderKeysClient(ClientHttpRequestFactory requests, String address) {
		this.client = RestClient.builder().requestFactory(requests).build();
		this.address = address;
	}

	@Override
	public JWKSet getJWKSet(JWKSetCacheRefreshEvaluator refreshEvaluator, long currentTime, SecurityContext context)
			throws RemoteKeySourceException {
		// Requests wait for the keys in turn, and one with an unseen key may ask twice. If each asked again, the waits would
		// add up.
		if (System.nanoTime() - failedAt < SHARED_FAILURE.toNanos()) {
			return lastKeysOr(new RestClientException("The identity provider gave no keys a moment ago"));
		}
		try {
			JWKSet keys = askForKeys();
			lastKeys = keys;
			down = false;
			return keys;
		}
		catch (RestClientException ex) {
			failedAt = System.nanoTime();
			down = true;
			JWKSet last = lastKeysOr(ex);
			log.warn("The identity provider gives no keys, so its last ones stay in use: {}", ex.getMessage());
			return last;
		}
	}

	private JWKSet lastKeysOr(RestClientException failure) throws RemoteKeySourceException {
		if (lastKeys == null) {
			throw new RemoteKeySourceException(failure.getMessage(), failure);
		}
		return lastKeys;
	}

	/**
	 * A proxy may answer for an identity provider that is down, with a page of its own and 200. A list without a key that
	 * can be used is no better, and must not replace the last keys (sign-in.md Q18).
	 */
	private JWKSet askForKeys() {
		String answer = client.get()
			.uri(URI.create(address))
			.accept(MediaType.APPLICATION_JSON, new MediaType("application", "jwk-set+json"))
			.retrieve()
			.body(String.class);
		try {
			JWKSet keys = JWKSet.parse(answer == null ? "" : answer);
			if (keys.isEmpty()) {
				throw new RestClientException("The answer contains no keys");
			}
			return keys;
		}
		catch (ParseException ex) {
			throw new RestClientException("The answer contains no keys", ex);
		}
	}

	@Override
	public void close() {
		// Nothing to close: the requests keep no connections of their own.
	}

	/**
	 * A token signed with a key that is not among the last ones may be good: the identity provider may have changed its key
	 * just before it went down. So it cannot be checked, which is not the same as a bad token (sign-in.md Q10).
	 */
	JWSKeySelector<SecurityContext> refusingToGuessWhileDown(JWSKeySelector<SecurityContext> selector) {
		return (header, context) -> {
			List<? extends Key> keys = selector.selectJWSKeys(header, context);
			if (keys.isEmpty() && down) {
				throw new RemoteKeySourceException("The identity provider is down, and its last keys do not include this one",
						null);
			}
			return keys;
		};
	}

}
