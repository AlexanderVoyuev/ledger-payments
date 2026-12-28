package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import com.nimbusds.jose.RemoteKeySourceException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import java.security.Key;
import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.RequestEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Asks the identity provider for its keys, and goes on with the last ones while it is down. Spring forgets them after 5
 * minutes, but Anna's token may still be valid then (sign-in.md Rule 7). There is no time limit: after a quiet hour the
 * last keys are an hour old, and her token is not.
 */
class IdentityProviderKeysClient extends RestTemplate {

	private static final Logger log = LoggerFactory.getLogger(IdentityProviderKeysClient.class);

	/** Long enough for everyone who waited for the same answer, and too short to notice once the keys are back. */
	private static final Duration SHARED_FAILURE = Duration.ofMillis(100);

	private volatile Object lastKeys;

	/** By {@link System#nanoTime()}, which does not jump when the clock is set. */
	private volatile long failedAt = System.nanoTime() - SHARED_FAILURE.toNanos();

	private volatile boolean down;

	IdentityProviderKeysClient(ClientHttpRequestFactory requests) {
		super(requests);
	}

	@Override
	public <T> ResponseEntity<T> exchange(RequestEntity<?> request, Class<T> responseType) {
		// Requests wait for the keys in turn, and one with an unseen key may ask twice. If each asked again, the waits would
		// add up.
		if (System.nanoTime() - failedAt < SHARED_FAILURE.toNanos()) {
			return lastKeysOr(new RestClientException("The identity provider gave no keys a moment ago"), responseType);
		}
		try {
			ResponseEntity<T> answer = super.exchange(request, responseType);
			if (!containsKeys(answer.getBody())) {
				throw new RestClientException("The answer contains no keys");
			}
			lastKeys = answer.getBody();
			down = false;
			return answer;
		}
		catch (RestClientException ex) {
			failedAt = System.nanoTime();
			down = true;
			ResponseEntity<T> last = lastKeysOr(ex, responseType);
			log.warn("The identity provider gives no keys, so its last ones stay in use: {}", ex.getMessage());
			return last;
		}
	}

	private <T> ResponseEntity<T> lastKeysOr(RestClientException failure, Class<T> responseType) {
		if (lastKeys == null) {
			throw failure;
		}
		return ResponseEntity.ok(responseType.cast(lastKeys));
	}

	/**
	 * A proxy may answer for an identity provider that is down, with a page of its own and 200. A list without a key that
	 * can be used is no better, and must not replace the last keys (sign-in.md Q18).
	 */
	private static boolean containsKeys(Object answer) {
		try {
			return answer instanceof String text && !JWKSet.parse(text).isEmpty();
		}
		catch (ParseException ex) {
			return false;
		}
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
