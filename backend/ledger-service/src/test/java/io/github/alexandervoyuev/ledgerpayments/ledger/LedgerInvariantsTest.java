package io.github.alexandervoyuev.ledgerpayments.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The invariant check must be able to fail, or it proves nothing. Each test breaks one invariant inside its own
 * transaction, which is rolled back: the zero-sum trigger only runs at commit, and no other test sees the change.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class LedgerInvariantsTest {

	private final JdbcClient jdbc;

	LedgerInvariantsTest(@Autowired JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Test
	void reportsAnEntryWhosePostingsDoNotSumToZero() {
		UUID settlement = internalAccount("SETTLEMENT");
		UUID entryId = UUID.randomUUID();
		jdbc.sql("""
				INSERT INTO journal_entry (id, source, source_id, kind, booked_at)
				VALUES (:id, 'invariants-test', :sourceId, 'FIRST_MONEY', :bookedAt)""")
			.param("id", entryId)
			.param("sourceId", UUID.randomUUID().toString())
			.param("bookedAt", OffsetDateTime.of(2026, 12, 22, 12, 0, 0, 0, ZoneOffset.UTC))
			.update();
		jdbc.sql("""
				INSERT INTO posting (entry_id, position, account_id, amount_minor, currency, balance_after_minor)
				VALUES (:entryId, 0, :accountId, -10000, 'EUR', -10000)""")
			.param("entryId", entryId)
			.param("accountId", settlement)
			.update();

		assertThat(LedgerInvariants.entriesThatDoNotSumToZero(jdbc))
			.contains("Entry %s sums to -10000 in EUR, not 0".formatted(entryId));
	}

	@Test
	void reportsABalanceThatIsNotTheSumOfItsPostings() {
		UUID fee = internalAccount("FEE");
		long posted = jdbc.sql("SELECT coalesce(sum(amount_minor), 0) FROM posting WHERE account_id = :id")
			.param("id", fee)
			.query(Long.class)
			.single();
		jdbc.sql("UPDATE account SET balance_minor = :posted + 1 WHERE id = :id")
			.param("posted", posted)
			.param("id", fee)
			.update();

		assertThat(LedgerInvariants.balancesThatAreNotTheSumOfTheirPostings(jdbc))
			.contains("Account %s (FEE) holds %d, but its postings sum to %d".formatted(fee, posted + 1, posted));
	}

	/** One of the bank's EUR accounts of this kind, created by a migration (book-journal-entry.md Q5). */
	private UUID internalAccount(String kind) {
		return jdbc.sql("SELECT id FROM account WHERE kind = :kind AND currency = 'EUR' ORDER BY id LIMIT 1")
			.param("kind", kind)
			.query(UUID.class)
			.single();
	}

}
