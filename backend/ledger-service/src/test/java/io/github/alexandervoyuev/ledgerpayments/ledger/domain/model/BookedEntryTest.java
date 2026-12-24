package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class BookedEntryTest {

	private static final UUID ANNA = UUID.fromString("00000000-0000-0000-0000-00000000000a");

	private static final UUID JOHN = UUID.fromString("00000000-0000-0000-0000-00000000000b");

	private static final UUID FEE = UUID.fromString("00000000-0000-0000-0000-0000000000fe");

	/** Every posting goes back, the fee included (reverse-journal-entry.md Rule 1, Q2). */
	@Test
	void mirrorsEveryPostingOnTheSameAccounts() {
		BookedEntry transfer = new BookedEntry(UUID.fromString("00000000-0000-0000-0000-0000000000e1"),
				Instant.parse("2026-12-23T10:15:30Z"),
				List.of(new BookedPosting(eur(ANNA, -5050), new Money(4950, Currency.EUR)),
						new BookedPosting(eur(JOHN, 5000), new Money(5000, Currency.EUR)),
						new BookedPosting(eur(FEE, 50), new Money(50, Currency.EUR))));

		assertThat(transfer.mirror())
			.isEqualTo(new JournalEntry(List.of(eur(ANNA, 5050), eur(JOHN, -5000), eur(FEE, -50))));
	}

	private static Posting eur(UUID accountId, long amountMinor) {
		return new Posting(accountId, new Money(amountMinor, Currency.EUR));
	}

}
