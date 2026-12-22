package io.github.alexandervoyuev.ledgerpayments.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * The ledger's invariants over everything a test class stored, checked after its last test (test-rules.md, "Invariant
 * check, after every suite"): every entry sums to zero in each currency (book-journal-entry.md Rule 1), and every
 * account's cached balance equals the sum of its postings (Rule 4). Each Spring test context has its own database, so
 * every test class that commits uses this extension. JUnit runs it after each {@code @Nested} rule class too, so a
 * broken invariant is reported after the rule whose tests broke it.
 */
public final class LedgerInvariants implements AfterAllCallback {

	@Override
	public void afterAll(ExtensionContext context) {
		JdbcClient jdbc = SpringExtension.getApplicationContext(context).getBean(JdbcClient.class);
		List<String> broken = new ArrayList<>(entriesThatDoNotSumToZero(jdbc));
		broken.addAll(balancesThatAreNotTheSumOfTheirPostings(jdbc));
		assertThat(broken).as("The ledger's invariants after %s", context.getDisplayName()).isEmpty();
	}

	static List<String> entriesThatDoNotSumToZero(JdbcClient jdbc) {
		return jdbc.sql("""
				SELECT entry_id, currency, sum(amount_minor) AS total FROM posting
				GROUP BY entry_id, currency HAVING sum(amount_minor) <> 0
				ORDER BY entry_id, currency""")
			.query((row, n) -> "Entry %s sums to %d in %s, not 0".formatted(row.getObject("entry_id"),
					row.getLong("total"), row.getString("currency")))
			.list();
	}

	static List<String> balancesThatAreNotTheSumOfTheirPostings(JdbcClient jdbc) {
		return jdbc.sql("""
				SELECT a.id, a.kind, a.balance_minor, coalesce(sum(p.amount_minor), 0) AS posted
				FROM account a LEFT JOIN posting p ON p.account_id = a.id
				GROUP BY a.id, a.kind, a.balance_minor
				HAVING a.balance_minor <> coalesce(sum(p.amount_minor), 0)
				ORDER BY a.id""")
			.query((row, n) -> "Account %s (%s) holds %d, but its postings sum to %d".formatted(row.getObject("id"),
					row.getString("kind"), row.getLong("balance_minor"), row.getLong("posted")))
			.list();
	}

}
