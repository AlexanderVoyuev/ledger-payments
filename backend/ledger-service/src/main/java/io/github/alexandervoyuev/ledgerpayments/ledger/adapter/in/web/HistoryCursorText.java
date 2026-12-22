package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.Base64;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.HistoryCursor;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.InvalidCursorException;

/**
 * A history's cursor as the client sees it: opaque text, safe in a URL. It names the account too, because a cursor
 * belongs to the history that gave it (posting-history.md Q8).
 */
final class HistoryCursorText {

	private HistoryCursorText() {
	}

	static String write(HistoryCursor cursor) {
		String ids = cursor.accountId() + ":" + cursor.entryId();
		return Base64.getUrlEncoder().withoutPadding().encodeToString(ids.getBytes(UTF_8));
	}

	/** Refuses any text that {@link #write} would not give, also one that Java's lenient UUID parsing would accept. */
	static HistoryCursor read(String text) {
		HistoryCursor cursor = parse(text);
		if (!write(cursor).equals(text)) {
			throw new InvalidCursorException();
		}
		return cursor;
	}

	private static HistoryCursor parse(String text) {
		try {
			String[] ids = new String(Base64.getUrlDecoder().decode(text), UTF_8).split(":");
			if (ids.length != 2) {
				throw new InvalidCursorException();
			}
			return new HistoryCursor(UUID.fromString(ids[0]), UUID.fromString(ids[1]));
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidCursorException();
		}
	}

}
