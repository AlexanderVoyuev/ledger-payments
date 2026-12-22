package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HistoryPageTest {

	private static final UUID ANNAS_ACCOUNT = UUID.fromString("3b7e1d9a-5c2f-4a86-b0e3-9d4c7a1f2e58");

	/**
	 * A page gives a cursor only when there are more postings (posting-history.md Rule 4, Q7). The history is read one
	 * line further than the page, so an exactly full last page has no next page; the cursor names the page's last line.
	 */
	@ParameterizedTest(name = "page of {0}, {1} lines found: {2} shown, next page {3}")
	@CsvSource(delimiter = '|', textBlock = """
			# page size | lines found, one further than the page | lines shown | next page
			2           | 3                                      | 2           | after line 2
			# exactly full, and no more postings
			3           | 3                                      | 3           | none
			2           | 1                                      | 1           | none
			2           | 0                                      | 0           | none
			""")
	void givesANextPageOnlyWhenThereAreMorePostings(int size, int found, int shown, String nextPage) {
		List<PostingLine> lines = IntStream.rangeClosed(1, found).mapToObj(HistoryPageTest::line).toList();

		HistoryPage page = HistoryPage.of(ANNAS_ACCOUNT, lines, size);

		assertThat(page.lines()).isEqualTo(lines.subList(0, shown));
		assertThat(page.next()).isEqualTo(nextPage.equals("none") ? Optional.empty()
				: Optional.of(new HistoryCursor(ANNAS_ACCOUNT, lines.get(shown - 1).entryId())));
	}

	/** The n-th line, newest first, each in an entry of its own. */
	private static PostingLine line(int n) {
		return new PostingLine(UUID.nameUUIDFromBytes(("entry-" + n).getBytes()), Instant.parse("2026-12-22T10:15:30Z"),
				new BookingSource("transfers-service", "T" + n, BookingKind.TRANSFER),
				new BookedPosting(new Posting(ANNAS_ACCOUNT, new Money(-100, Currency.EUR)), new Money(1000, Currency.EUR)));
	}

}
