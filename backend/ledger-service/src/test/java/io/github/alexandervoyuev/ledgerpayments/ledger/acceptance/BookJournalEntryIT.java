package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock.MovableClock;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestTokens;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Acceptance tests for {@code docs/specs/book-journal-entry.md}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class BookJournalEntryIT {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Marks an answer as the repeat of an earlier one (web-rules.md). */
    private static final String REPLAYED = "Idempotent-Replayed";

    /** The most one posting may move: 1,000,000,000.00 (Q14). */
    private static final long LARGEST_POSTING_MINOR = 100_000_000_000L;

    /** The caller in most examples. It signs in as itself, with the permission to book (Q11). */
    private static final String TRANSFERS_SERVICE = "transfers-service";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    /** The service's clock, so a test can tell when an entry was booked. */
    private final MovableClock clock;

    BookJournalEntryIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired MovableClock clock) {
        this.mvc = mvc;
        this.json = json;
        this.clock = clock;
    }

    @Nested
    @DisplayName("Rule 1: Must book only an entry whose postings balance")
    class Rule1 {

        // A bank officer funds Anna from SETTLEMENT with what she starts with, and Maria with 10.00 USD when her account is
        // USD. That covers every debit in the row, so a refused row is refused only for the reason it names. Everyone else
        // starts at 0.00. FEE is one of the EUR fee sub-accounts.
        @ParameterizedTest(name = "{0}; Anna starts with {1}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # postings, in minor units                                         | Anna starts with | outcome
                Anna -5000 EUR, John +5000 EUR                                     | 5050             | booked
                Anna -5050 EUR, John +5000 EUR, FEE +50 EUR                        | 5050             | booked: one entry, three postings
                # one minor unit short
                Anna -5000 EUR, John +4999 EUR                                     | 5050             | refused: does not balance
                Anna -5000 EUR                                                     | 5050             | refused: an entry needs two or more postings
                Anna -5000 EUR, John +5000 EUR, Maria 0 EUR                        | 5050             | refused: a posting must move money
                none                                                               | 5050             | refused
                # each currency balances on its own
                Anna -5000 EUR, John +5000 EUR, Maria -1000 USD, Peter +1000 USD   | 5050             | refused: one currency per entry
                Anna -5000 EUR, Anna -50 EUR, John +5000 EUR, FEE +50 EUR          | 5050             | refused: one posting per account
                # the cap on one posting (Q14), and one minor unit more
                Anna -100000000000 EUR, John +100000000000 EUR                     | 100000000000     | booked; the largest posting
                Anna -100000000001 EUR, John +100000000001 EUR                     | 100000000001     | refused: a posting moves at most 1,000,000,000.00
                """)
        void booksOnlyAnEntryWhosePostingsBalance(String postings, long annaStartsWith, String outcome) {
            List<Posting> sent = postings(postings);
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            for (Posting posting : sent) {
                holders.computeIfAbsent(posting.holder(), holder -> switch (holder) {
                    case "FEE" -> new Holder(null, internalAccountId("FEE", "EUR"));
                    case "Maria", "Peter" -> openCustomerAccount(posting.currency());
                    default -> throw new IllegalArgumentException(holder);
                });
            }
            fundFromSettlement(holders.get("Anna").accountId(), annaStartsWith, "EUR");
            if (sent.contains(new Posting("Maria", -1000, "USD"))) {
                fundFromSettlement(holders.get("Maria").accountId(), 1000, "USD");
            }
            Map<String, Long> before = balances(holders);

            MvcTestResult response = book(UUID.randomUUID().toString(), sent, holders);

            switch (outcome) {
                case "booked" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode entry = body(response);
                    assertIsEntryId(entry);
                    assertThat(entry.required("postings")).hasSize(2);
                    assertPosting(entry, holders.get("Anna"), -5000L, 50L);
                    assertPosting(entry, holders.get("John"), 5000L, 5000L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(50L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                }
                case "booked: one entry, three postings" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode entry = body(response);
                    assertIsEntryId(entry);
                    assertThat(entry.required("postings")).hasSize(3);
                    assertPosting(entry, holders.get("Anna"), -5050L, 0L);
                    assertPosting(entry, holders.get("John"), 5000L, 5000L);
                    // Every test books to the fee sub-accounts and nothing rolls back, so only the change on FEE is known.
                    JsonNode fee = posting(entry, holders.get("FEE"));
                    assertThat(fee.required("amountMinor").longValue()).isEqualTo(50L);
                    assertThat(fee.required("currency").asString()).isEqualTo("EUR");
                    assertThat(fee.required("balanceAfterMinor").longValue() - before.get("FEE")).isEqualTo(50L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                    assertThat(balance(holders.get("FEE")) - before.get("FEE")).isEqualTo(50L);
                }
                case "booked; the largest posting" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode entry = body(response);
                    assertIsEntryId(entry);
                    assertThat(entry.required("postings")).hasSize(2);
                    assertPosting(entry, holders.get("Anna"), -100000000000L, 0L);
                    assertPosting(entry, holders.get("John"), 100000000000L, 100000000000L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
                    assertThat(balance(holders.get("John"))).isEqualTo(100000000000L);
                }
                case "refused", "refused: does not balance", "refused: an entry needs two or more postings",
                        "refused: a posting must move money", "refused: one currency per entry",
                        "refused: one posting per account", "refused: a posting moves at most 1,000,000,000.00" -> {
                    // An invalid request from a broken caller, not a business rejection (Q4).
                    assertThat(response).hasStatus(400);
                    JsonNode problem = body(response);
                    assertThat(problem.path("code").asString()).isEqualTo("VALIDATION_FAILED");
                    assertThat(problem.has("id")).isFalse();
                    assertThat(problem.has("postings")).isFalse();
                    // Nothing booked: Anna keeps what she started with, and no other balance moved.
                    assertThat(balance(holders.get("Anna"))).isEqualTo(annaStartsWith);
                    assertThat(balances(holders)).isEqualTo(before);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

    }

    @Nested
    @DisplayName("Rule 2: Must post only to an existing account, in that account's currency")
    class Rule2 {

        // A bank officer funds Anna with 50.00 EUR from SETTLEMENT, so a refused row is refused only for the reason it
        // names: the account Anna sends to. Its refusals are business rejections (Q18).
        @ParameterizedTest(name = "{0}; {1}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # postings, in minor units           | accounts                          | outcome
                Anna -5000 EUR, John +5000 EUR       | both EUR                          | booked
                Anna -5000 EUR, John +5000 EUR       | John's account is USD             | refused: currency mismatch
                Anna -5000 EUR, Unknown +5000 EUR    | the second account does not exist | refused: account not found
                """)
        void postsOnlyToAnExistingAccountInThatAccountsCurrency(String postings, String accounts, String outcome) {
            List<Posting> sent = postings(postings);
            Holder anna = openCustomerAccount("EUR");
            Holder second = switch (accounts) {
                case "both EUR" -> openCustomerAccount("EUR");
                case "John's account is USD" -> openCustomerAccount("USD");
                // An id no account has; nothing can be read from it.
                case "the second account does not exist" -> new Holder(null, UUID.randomUUID().toString());
                default -> throw new IllegalArgumentException(accounts);
            };
            fundFromSettlement(anna.accountId(), 5000, "EUR");
            Map<String, Holder> holders = Map.of("Anna", anna, sent.get(1).holder(), second);

            MvcTestResult response = book(UUID.randomUUID().toString(), sent, holders);

            switch (outcome) {
                case "booked" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode entry = body(response);
                    assertIsEntryId(entry);
                    assertThat(entry.required("postings")).hasSize(2);
                    assertPosting(entry, anna, -5000L, 0L);
                    assertPosting(entry, second, 5000L, 5000L);
                    assertThat(balance(anna)).isEqualTo(0L);
                    assertThat(balance(second)).isEqualTo(5000L);
                }
                case "refused: currency mismatch" -> {
                    assertRefused(response, "CURRENCY_MISMATCH");
                    // Nothing booked: Anna keeps her 50.00 EUR, and John's USD account still holds nothing.
                    assertThat(balance(anna)).isEqualTo(5000L);
                    assertThat(balance(second)).isEqualTo(0L);
                }
                case "refused: account not found" -> {
                    assertRefused(response, "ACCOUNT_NOT_FOUND");
                    // Nothing booked, Anna keeps her balance.
                    assertThat(balance(anna)).isEqualTo(5000L);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        @Test
        @DisplayName("Counter-example: a closed account is an account that exists, but a booking that touches it is refused as "
                + "\"account closed\" (`close-account.md` Rule 3), not as \"account not found\".")
        void refusesABookingThatTouchesAClosedAccountAsAccountClosed() {
            Holder anna = openCustomerAccount("EUR");
            Holder john = openCustomerAccount("EUR");
            fundFromSettlement(anna.accountId(), 5000, "EUR");
            close(john);

            MvcTestResult response = book(UUID.randomUUID().toString(), postings("Anna -5000 EUR, John +5000 EUR"),
                    Map.of("Anna", anna, "John", john));

            assertRefused(response, "ACCOUNT_CLOSED");
            // Nothing booked: Anna keeps her 50.00 EUR, and John's closed account still holds nothing.
            assertThat(balance(anna)).isEqualTo(5000L);
            assertThat(balance(john)).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 3: Must never take a customer account below zero")
    class Rule3 {

        // A bank officer funds Anna from SETTLEMENT with her balance. FEE is one of the EUR fee sub-accounts and SETTLEMENT
        // the EUR settlement account: every test books to them and nothing rolls back, so only their change is known.
        // SETTLEMENT is below zero already from every funding before, so the 0.00 EUR it holds in the spec cannot be set
        // up; the row checks that it goes 100.00 EUR further below.
        @ParameterizedTest(name = "{0} holds {1}; {2}: {3}")
        @CsvSource(delimiter = '|', textBlock = """
                # account debited | its balance | entry, in minor units                       | outcome
                Anna's            | 5050        | Anna -5050 EUR, John +5000 EUR, FEE +50 EUR | booked; Anna 0.00 EUR
                # one minor unit short: the check is on what she is debited, fee included
                Anna's            | 5049        | Anna -5050 EUR, John +5000 EUR, FEE +50 EUR | refused: insufficient funds
                SETTLEMENT EUR    | 0           | SETTLEMENT -10000 EUR, Anna +10000 EUR      | booked; SETTLEMENT -100.00 EUR
                """)
        void neverTakesACustomerAccountBelowZero(String debited, long itsBalance, String entry, String outcome) {
            List<Posting> sent = postings(entry);
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            for (Posting posting : sent) {
                holders.computeIfAbsent(posting.holder(), holder -> switch (holder) {
                    case "John" -> openCustomerAccount("EUR");
                    case "FEE", "SETTLEMENT" -> new Holder(null, internalAccountId(holder, "EUR"));
                    default -> throw new IllegalArgumentException(holder);
                });
            }
            if (debited.equals("Anna's")) {
                fundFromSettlement(holders.get("Anna").accountId(), itsBalance, "EUR");
            }
            Map<String, Long> before = balances(holders);

            MvcTestResult response = switch (debited) {
                case "Anna's" -> book(UUID.randomUUID().toString(), sent, holders);
                // Only a bank officer books from SETTLEMENT (Rule 7).
                case "SETTLEMENT EUR" -> bookAsOfficer(sent, holders);
                default -> throw new IllegalArgumentException(debited);
            };

            switch (outcome) {
                case "booked; Anna 0.00 EUR" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode booked = body(response);
                    assertIsEntryId(booked);
                    assertThat(booked.required("postings")).hasSize(3);
                    assertPosting(booked, holders.get("Anna"), -5050L, 0L);
                    assertPosting(booked, holders.get("John"), 5000L, 5000L);
                    JsonNode fee = posting(booked, holders.get("FEE"));
                    assertThat(fee.required("amountMinor").longValue()).isEqualTo(50L);
                    assertThat(fee.required("currency").asString()).isEqualTo("EUR");
                    assertThat(fee.required("balanceAfterMinor").longValue() - before.get("FEE")).isEqualTo(50L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                    assertThat(balance(holders.get("FEE")) - before.get("FEE")).isEqualTo(50L);
                }
                case "refused: insufficient funds" -> {
                    assertRefused(response, "INSUFFICIENT_FUNDS");
                    // Nothing booked: Anna keeps 50.49 EUR, John and FEE unchanged.
                    assertThat(balance(holders.get("Anna"))).isEqualTo(5049L);
                    assertThat(balance(holders.get("John"))).isEqualTo(0L);
                    assertThat(balance(holders.get("FEE"))).isEqualTo(before.get("FEE"));
                }
                case "booked; SETTLEMENT -100.00 EUR" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode booked = body(response);
                    assertIsEntryId(booked);
                    assertThat(booked.required("postings")).hasSize(2);
                    JsonNode settlement = posting(booked, holders.get("SETTLEMENT"));
                    assertThat(settlement.required("amountMinor").longValue()).isEqualTo(-10000L);
                    assertThat(settlement.required("currency").asString()).isEqualTo("EUR");
                    assertThat(settlement.required("balanceAfterMinor").longValue() - before.get("SETTLEMENT"))
                        .isEqualTo(-10000L);
                    assertPosting(booked, holders.get("Anna"), 10000L, 10000L);
                    assertThat(balance(holders.get("SETTLEMENT")) - before.get("SETTLEMENT")).isEqualTo(-10000L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        @Test
        @DisplayName("The one where Anna holds 100.00 EUR, and two bookings arrive at the same moment: Anna −60.00, John +60.00 "
                + "and Anna −50.00, Maria +50.00. One is booked and the other is refused as \"insufficient funds\". Anna ends "
                + "at 40.00 or 50.00 EUR, never below zero.")
        void refusesOneOfTwoBookingsAtTheSameMomentThatTogetherWouldTakeAnnaBelowZero() throws Exception {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("Maria", openCustomerAccount("EUR"));
            fundFromSettlement(holders.get("Anna").accountId(), 10000, "EUR");
            List<List<Posting>> entries = List.of(postings("Anna -6000 EUR, John +6000 EUR"),
                    postings("Anna -5000 EUR, Maria +5000 EUR"));

            List<MvcTestResult> responses = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(entries.size())) {
                List<Future<MvcTestResult>> sent = entries.stream()
                        .map(entry -> callers.submit(() -> {
                            start.await();
                            return book(UUID.randomUUID().toString(), entry, holders);
                        }))
                        .toList();
                start.countDown();
                for (Future<MvcTestResult> answer : sent) {
                    responses.add(answer.get(30, SECONDS));
                }
            }

            MvcTestResult toJohn = responses.get(0);
            boolean johnBooked = toJohn.getUnresolvedException() == null && toJohn.getResponse().getStatus() == 201;
            MvcTestResult booked = johnBooked ? toJohn : responses.get(1);
            assertThat(booked).hasStatus(201);
            assertRefused(johnBooked ? responses.get(1) : toJohn, "INSUFFICIENT_FUNDS");
            JsonNode entry = body(booked);
            assertThat(entry.required("postings")).hasSize(2);
            if (johnBooked) {
                assertPosting(entry, holders.get("Anna"), -6000L, 4000L);
                assertPosting(entry, holders.get("John"), 6000L, 6000L);
                assertThat(balances(holders)).containsExactly(Map.entry("Anna", 4000L), Map.entry("John", 6000L),
                        Map.entry("Maria", 0L));
            }
            else {
                assertPosting(entry, holders.get("Anna"), -5000L, 5000L);
                assertPosting(entry, holders.get("Maria"), 5000L, 5000L);
                assertThat(balances(holders)).containsExactly(Map.entry("Anna", 5000L), Map.entry("John", 0L),
                        Map.entry("Maria", 5000L));
            }
        }

    }

    @Nested
    @DisplayName("Rule 4: Must keep every balance equal to the sum of its postings")
    class Rule4 {

        @Test
        @DisplayName("The one where Anna holds 50.50 EUR and John 0.00 EUR, and Anna −50.50, John +50.00, FEE +0.50 is booked. Anna "
                + "reads her account straight away and sees 0.00 EUR; John sees 50.00 EUR. Each posting records the balance after "
                + "it: Anna 0.00, John 50.00, FEE 0.50.")
        void showsTheNewBalancesStraightAwayAndRecordsTheBalanceAfterEachPosting() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            fundFromSettlement(holders.get("Anna").accountId(), 5050, "EUR");
            long feeBefore = balance(holders.get("FEE"));

            MvcTestResult response = book(UUID.randomUUID().toString(),
                    postings("Anna -5050 EUR, John +5000 EUR, FEE +50 EUR"), holders);

            assertThat(response).hasStatus(201);
            JsonNode entry = body(response);
            assertThat(entry.required("postings")).hasSize(3);
            assertPosting(entry, holders.get("Anna"), -5050L, 0L);
            assertPosting(entry, holders.get("John"), 5000L, 5000L);
            // Every test books to the fee sub-accounts and nothing rolls back, so only the change on FEE is known.
            JsonNode fee = posting(entry, holders.get("FEE"));
            assertThat(fee.required("amountMinor").longValue()).isEqualTo(50L);
            assertThat(fee.required("balanceAfterMinor").longValue() - feeBefore).isEqualTo(50L);
            assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        @Test
        @DisplayName("The one where Anna and John each hold 100.00 EUR, and Anna −10.00, John +10.00 and John −20.00, Anna +20.00 "
                + "arrive at the same moment. Both are booked, neither waits for ever, and Anna ends at 110.00 EUR, John at "
                + "90.00 EUR.")
        void booksTwoOppositeEntriesBetweenTheSameAccountsAtTheSameMoment() throws Exception {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            fundFromSettlement(holders.get("Anna").accountId(), 10000, "EUR");
            fundFromSettlement(holders.get("John").accountId(), 10000, "EUR");
            List<List<Posting>> entries = List.of(postings("Anna -1000 EUR, John +1000 EUR"),
                    postings("John -2000 EUR, Anna +2000 EUR"));

            List<MvcTestResult> responses = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(entries.size())) {
                List<Future<MvcTestResult>> sent = entries.stream()
                        .map(entry -> callers.submit(() -> {
                            start.await();
                            return book(UUID.randomUUID().toString(), entry, holders);
                        }))
                        .toList();
                start.countDown();
                // Neither waits for ever: a deadlock would end one of them with an error, or keep it here.
                for (Future<MvcTestResult> answer : sent) {
                    responses.add(answer.get(30, SECONDS));
                }
            }

            assertThat(responses.get(0)).hasStatus(201);
            assertThat(responses.get(1)).hasStatus(201);
            JsonNode annaToJohn = body(responses.get(0));
            JsonNode johnToAnna = body(responses.get(1));
            assertThat(annaToJohn.required("postings")).hasSize(2);
            assertThat(johnToAnna.required("postings")).hasSize(2);
            // Each posting records the balance after it, in whichever order the two were booked.
            if (posting(annaToJohn, holders.get("Anna")).required("balanceAfterMinor").longValue() == 9000L) {
                assertPosting(annaToJohn, holders.get("Anna"), -1000L, 9000L);
                assertPosting(annaToJohn, holders.get("John"), 1000L, 11000L);
                assertPosting(johnToAnna, holders.get("John"), -2000L, 9000L);
                assertPosting(johnToAnna, holders.get("Anna"), 2000L, 11000L);
            }
            else {
                assertPosting(johnToAnna, holders.get("John"), -2000L, 8000L);
                assertPosting(johnToAnna, holders.get("Anna"), 2000L, 12000L);
                assertPosting(annaToJohn, holders.get("Anna"), -1000L, 11000L);
                assertPosting(annaToJohn, holders.get("John"), 1000L, 9000L);
            }
            assertThat(balances(holders)).containsExactly(Map.entry("Anna", 11000L), Map.entry("John", 9000L));
        }

        @Test
        @DisplayName("Counter-example: The one where Anna holds 100.00 EUR in one account and opens a second EUR account. The new "
                + "account shows 0.00 EUR, and the first keeps 100.00 EUR (`open-account.md` Rule 2).")
        void opensASecondAccountWithNothingInItAndLeavesTheFirstAsItWas() {
            Holder first = openCustomerAccount("EUR");
            fundFromSettlement(first.accountId(), 10000, "EUR");

            Holder second = openAccount(first.customerId(), "EUR");

            assertThat(second.accountId()).isNotEqualTo(first.accountId());
            assertThat(balance(second)).isEqualTo(0L);
            assertThat(balance(first)).isEqualTo(10000L);
        }

        // That a booked entry is never changed is the database's own safeguard: the service's role may not UPDATE or
        // DELETE an entry or a posting (Q8, JournalPersistenceAdapterTest). No API changes an entry.
        @Test
        @DisplayName("A booked entry is never changed. Its answer shows the entry, when it was booked, and each posting with the "
                + "balance after it.")
        void answersWithTheEntryWhenItWasBookedAndEachPostingWithTheBalanceAfterIt() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            fundFromSettlement(holders.get("Anna").accountId(), 5000, "EUR");
            Instant beforeBooking = clock.instant().truncatedTo(ChronoUnit.MICROS);

            MvcTestResult response = book(UUID.randomUUID().toString(), postings("Anna -5000 EUR, John +5000 EUR"), holders);
            Instant afterBooking = clock.instant();

            assertThat(response).hasStatus(201);
            JsonNode entry = body(response);
            assertIsEntryId(entry);
            String bookedAt = entry.path("bookedAt").asString();
            assertThat(bookedAt).endsWith("Z");
            assertThat(Instant.parse(bookedAt)).isBetween(beforeBooking, afterBooking);
            assertThat(entry.required("postings")).hasSize(2);
            assertPosting(entry, holders.get("Anna"), -5000L, 0L);
            assertPosting(entry, holders.get("John"), 5000L, 5000L);
        }

    }

    @Nested
    @DisplayName("Rule 5: Must book at most once per caller's request id")
    class Rule5 {

        // transfers-service first sent T1, and E1 was booked: Anna -50.50, John +50.00, FEE +0.50. A bank officer funds
        // Anna with 101.00 EUR first, enough for T1 twice, so a second booking would go through and show in her balance
        // rather than be refused for lack of funds. FEE is shared by every test, so only its change is known.
        @ParameterizedTest(name = "{0}: {4}")
        @CsvSource(delimiter = '|', textBlock = """
                # next request                                                  | id | postings, in minor units                    | days later | outcome
                T1, the same postings (a retry, for example after a timeout)    | T1 | Anna -5050 EUR, John +5000 EUR, FEE +50 EUR | 0          | E1 again
                T1, the same postings, three days later                         | T1 | Anna -5050 EUR, John +5000 EUR, FEE +50 EUR | 3          | E1 again
                T1, other postings (Anna −20.00, John +20.00)                   | T1 | Anna -2000 EUR, John +2000 EUR              | 0          | refused: id already used for another booking
                T2, the same postings as T1                                     | T2 | Anna -5050 EUR, John +5000 EUR, FEE +50 EUR | 0          | booked as a new entry E2
                """)
        void booksAtMostOncePerCallersRequestId(String nextRequest, String id, String postings, long daysLater,
                String outcome) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            fundFromSettlement(holders.get("Anna").accountId(), 10100, "EUR");
            long feeBefore = balance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            MvcTestResult first = book(t1, postings("Anna -5050 EUR, John +5000 EUR, FEE +50 EUR"), holders);
            assertThat(first).hasStatus(201).doesNotContainHeader(REPLAYED);
            String e1 = body(first).required("id").asString();
            clock.moveForward(Duration.ofDays(daysLater));

            MvcTestResult next = book(id.equals("T1") ? t1 : UUID.randomUUID().toString(), postings(postings), holders);

            switch (outcome) {
                case "E1 again" -> {
                    // Marked as a repeat; nothing booked; balances unchanged.
                    assertThat(next).hasStatus(201).hasHeader(REPLAYED, "true");
                    assertThat(body(next)).isEqualTo(body(first));
                    assertThat(body(next).required("id").asString()).isEqualTo(e1);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(5050L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                    assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
                }
                case "refused: id already used for another booking" -> {
                    assertRefused(next, "IDEMPOTENCY_KEY_REUSED");
                    // Nothing booked: the balances are as E1 left them.
                    assertThat(balance(holders.get("Anna"))).isEqualTo(5050L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                    assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
                }
                case "booked as a new entry E2" -> {
                    // Two transfers of the same amount are two bookings.
                    assertThat(next).hasStatus(201).doesNotContainHeader(REPLAYED);
                    JsonNode e2 = body(next);
                    assertIsEntryId(e2);
                    assertThat(e2.required("id").asString()).isNotEqualTo(e1);
                    assertThat(e2.required("postings")).hasSize(3);
                    assertPosting(e2, holders.get("Anna"), -5050L, 0L);
                    assertPosting(e2, holders.get("John"), 5000L, 10000L);
                    JsonNode fee = posting(e2, holders.get("FEE"));
                    assertThat(fee.required("amountMinor").longValue()).isEqualTo(50L);
                    assertThat(fee.required("balanceAfterMinor").longValue() - feeBefore).isEqualTo(100L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
                    assertThat(balance(holders.get("John"))).isEqualTo(10000L);
                    assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(100L);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        @Test
        @DisplayName("The one where T1 and its retry arrive at the same moment. One entry is booked, and both get E1.")
        void booksOnceWhenARequestAndItsRetryArriveAtTheSameMoment() throws Exception {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            // Enough for T1 twice, so a second booking would go through rather than be refused for lack of funds.
            fundFromSettlement(holders.get("Anna").accountId(), 10100, "EUR");
            long feeBefore = balance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            List<Posting> sent = postings("Anna -5050 EUR, John +5000 EUR, FEE +50 EUR");

            List<MvcTestResult> responses = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
                List<Future<MvcTestResult>> answers = List.of(callers.submit(() -> {
                    start.await();
                    return book(t1, sent, holders);
                }), callers.submit(() -> {
                    start.await();
                    return book(t1, sent, holders);
                }));
                start.countDown();
                for (Future<MvcTestResult> answer : answers) {
                    responses.add(answer.get(30, SECONDS));
                }
            }

            assertThat(responses.get(0)).hasStatus(201);
            assertThat(responses.get(1)).hasStatus(201);
            // Both get E1: the same answer, one of them marked as the repeat.
            assertThat(body(responses.get(1))).isEqualTo(body(responses.get(0)));
            assertThat(responses.stream().filter(response -> response.getResponse().getHeader(REPLAYED) != null))
                .singleElement()
                .satisfies(repeat -> assertThat(repeat).hasHeader(REPLAYED, "true"));
            JsonNode e1 = body(responses.get(0));
            assertThat(e1.required("postings")).hasSize(3);
            assertPosting(e1, holders.get("Anna"), -5050L, 5050L);
            assertPosting(e1, holders.get("John"), 5000L, 5000L);
            // One entry is booked.
            assertThat(balance(holders.get("Anna"))).isEqualTo(5050L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        @Test
        @DisplayName("Counter-example: The one where T3 (Anna −50.50, John +50.00, FEE +0.50) is refused because Anna holds 30.00 "
                + "EUR. She then receives 30.00 EUR, and T3 is retried. It is booked, because a refused booking is not "
                + "remembered.")
        void booksARetryOfARefusedBookingBecauseARefusalIsNotRemembered() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            fundFromSettlement(holders.get("Anna").accountId(), 3000, "EUR");
            String t3 = UUID.randomUUID().toString();
            List<Posting> sent = postings("Anna -5050 EUR, John +5000 EUR, FEE +50 EUR");
            assertRefused(book(t3, sent, holders), "INSUFFICIENT_FUNDS");
            fundFromSettlement(holders.get("Anna").accountId(), 3000, "EUR");
            long feeBefore = balance(holders.get("FEE"));

            MvcTestResult retry = book(t3, sent, holders);

            assertThat(retry).hasStatus(201).doesNotContainHeader(REPLAYED);
            JsonNode t3Entry = body(retry);
            assertIsEntryId(t3Entry);
            assertThat(t3Entry.required("postings")).hasSize(3);
            assertPosting(t3Entry, holders.get("Anna"), -5050L, 950L);
            assertPosting(t3Entry, holders.get("John"), 5000L, 5000L);
            assertThat(posting(t3Entry, holders.get("FEE")).required("amountMinor").longValue()).isEqualTo(50L);
            assertThat(balance(holders.get("Anna"))).isEqualTo(950L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        // T1 is booked as in the table above. Its resend names the same postings, John first.
        @Test
        @DisplayName("Q19: T1 resent as John +50.00, Anna −50.50, FEE +0.50 is refused like any other body: the id is already "
                + "used for another booking.")
        void refusesTheSamePostingsInAnotherOrderAsAnotherBody() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            fundFromSettlement(holders.get("Anna").accountId(), 10100, "EUR");
            long feeBefore = balance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, postings("Anna -5050 EUR, John +5000 EUR, FEE +50 EUR"), holders)).hasStatus(201);

            MvcTestResult resent = book(t1, postings("John +5000 EUR, Anna -5050 EUR, FEE +50 EUR"), holders);

            assertRefused(resent, "IDEMPOTENCY_KEY_REUSED");
            // Nothing booked: the balances are as E1 left them.
            assertThat(balance(holders.get("Anna"))).isEqualTo(5050L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(balance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        // Each id is unique to its test: the longest ones start with a random UUID and are padded to their length.
        @ParameterizedTest(name = "an id {0}: {1}")
        @DisplayName("Q20: a blank id (empty or only spaces), or one longer than 255 characters, is refused as an invalid "
                + "request, and nothing is booked; an id of 255 characters is booked.")
        @CsvSource(delimiter = '|', textBlock = """
                # the caller's id   | outcome
                empty               | refused as an invalid request
                of only spaces      | refused as an invalid request
                of 256 characters   | refused as an invalid request
                # the longest id allowed
                of 255 characters   | booked
                """)
        void limitsTheCallersIdAsForAccounts(String id, String outcome) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            fundFromSettlement(holders.get("Anna").accountId(), 5000, "EUR");
            Map<String, Long> before = balances(holders);
            String callerId = switch (id) {
                case "empty" -> "";
                case "of only spaces" -> "   ";
                case "of 256 characters" -> padded(256);
                case "of 255 characters" -> padded(255);
                default -> throw new IllegalArgumentException(id);
            };

            MvcTestResult response = book(callerId, postings("Anna -5000 EUR, John +5000 EUR"), holders);

            switch (outcome) {
                case "booked" -> {
                    assertThat(response).hasStatus(201).doesNotContainHeader(REPLAYED);
                    JsonNode booked = body(response);
                    assertIsEntryId(booked);
                    assertThat(booked.required("postings")).hasSize(2);
                    assertPosting(booked, holders.get("Anna"), -5000L, 0L);
                    assertPosting(booked, holders.get("John"), 5000L, 5000L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                }
                case "refused as an invalid request" -> {
                    assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
                    assertThat(body(response).path("code").asString()).isEqualTo("VALIDATION_FAILED");
                    assertThat(balances(holders)).isEqualTo(before);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        /** An id of exactly {@code length} characters that no other test uses. */
        private static String padded(int length) {
            String unique = UUID.randomUUID().toString();
            return unique + "k".repeat(length - unique.length());
        }

    }

    @Nested
    @DisplayName("Rule 6: Must book only for a trusted caller")
    class Rule6 {

        // Anna holds 50.00 EUR, so the transfer could be booked, and a refusal is about who asks. The row "anyone from
        // outside the internal network" is the gateway's: it never routes /internal/**, proven by
        // GatewayRoutesTests.doesNotRouteInternalPaths, and cannot be reached from inside ledger-service. "No identity, or
        // an invalid one" and the identity with both permissions (Q17) are one row each way: Q17 lets neither permission
        // win, so the entry either could book alone is refused.
        @ParameterizedTest(name = "{0}: {3}")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks                                                                                   | kind        | entry, in minor units                  | outcome
                transfers-service, on the internal network, with its own valid identity                     | TRANSFER    | Anna -5000 EUR, John +5000 EUR         | booked
                a caller on the internal network with no identity                                            | TRANSFER    | Anna -5000 EUR, John +5000 EUR         | refused as not signed in; nothing booked
                a caller on the internal network with an invalid identity                                    | TRANSFER    | Anna -5000 EUR, John +5000 EUR         | refused as not signed in; nothing booked
                a caller with a valid identity but no permission to book                                     | TRANSFER    | Anna -5000 EUR, John +5000 EUR         | refused: "missing permission"; nothing booked
                a caller whose identity carries both the permission to book and the officer's permission    | TRANSFER    | Anna -5000 EUR, John +5000 EUR         | refused: "missing permission"; nothing booked
                a caller whose identity carries both the permission to book and the officer's permission    | FIRST_MONEY | SETTLEMENT -10000 EUR, Anna +10000 EUR | refused: "missing permission"; nothing booked
                """)
        void booksOnlyForATrustedCaller(String whoAsks, String kind, String entry, String outcome) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("SETTLEMENT", new Holder(null, internalAccountId("SETTLEMENT", "EUR")));
            fundFromSettlement(holders.get("Anna").accountId(), 5000, "EUR");
            Map<String, Long> before = balances(holders);
            String token = switch (whoAsks) {
                case "transfers-service, on the internal network, with its own valid identity" ->
                    TestTokens.serviceTokenFor(TRANSFERS_SERVICE);
                case "a caller on the internal network with no identity" -> null;
                case "a caller on the internal network with an invalid identity" ->
                    TestTokens.tokenSignedByAnotherKeyFor(TRANSFERS_SERVICE);
                case "a caller with a valid identity but no permission to book" ->
                    TestTokens.tokenFor(holders.get("Anna").customerId());
                case "a caller whose identity carries both the permission to book and the officer's permission" ->
                    TestTokens.serviceAndOfficerTokenFor(TRANSFERS_SERVICE);
                default -> throw new IllegalArgumentException(whoAsks);
            };

            MvcTestResult response = token == null
                    ? sendWithoutIdentity(UUID.randomUUID().toString(), kind, postings(entry), holders)
                    : send(token, UUID.randomUUID().toString(), kind, postings(entry), holders);

            switch (outcome) {
                case "booked" -> {
                    assertThat(response).hasStatus(201).doesNotContainHeader(REPLAYED);
                    JsonNode booked = body(response);
                    assertIsEntryId(booked);
                    assertThat(booked.required("postings")).hasSize(2);
                    assertPosting(booked, holders.get("Anna"), -5000L, 0L);
                    assertPosting(booked, holders.get("John"), 5000L, 5000L);
                    assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
                    assertThat(balance(holders.get("John"))).isEqualTo(5000L);
                }
                case "refused as not signed in; nothing booked" -> {
                    assertProblem(response, 401, "UNAUTHENTICATED");
                    assertThat(balances(holders)).isEqualTo(before);
                }
                case "refused: \"missing permission\"; nothing booked" -> {
                    assertProblem(response, 403, "MISSING_PERMISSION");
                    assertThat(balances(holders)).isEqualTo(before);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        // transfers-service books with its own identity, never with Anna's, so her sign-in can have ended long before the
        // retry. Either the first attempt never reached the ledger and the retry books T1, or it was booked and the retry
        // gets E1 again.
        @ParameterizedTest(name = "{0}: {1}")
        @DisplayName("The one where the recovery job retries T1 hours after Anna signed out. It is booked, or gets E1 again, "
                + "because booking does not depend on Anna's sign-in.")
        @CsvSource(delimiter = '|', textBlock = """
                # first attempt             | outcome
                never reached the ledger    | booked
                booked as E1                | E1 again
                """)
        void booksARetryOfTheRecoveryJobWithoutTheCustomersSignIn(String firstAttempt, String outcome) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            fundFromSettlement(holders.get("Anna").accountId(), 5000, "EUR");
            String t1 = UUID.randomUUID().toString();
            List<Posting> sent = postings("Anna -5000 EUR, John +5000 EUR");
            MvcTestResult first = firstAttempt.equals("booked as E1") ? book(t1, sent, holders) : null;
            clock.moveForward(Duration.ofHours(5));

            MvcTestResult retry = book(t1, sent, holders);

            switch (outcome) {
                case "booked" -> assertThat(retry).hasStatus(201).doesNotContainHeader(REPLAYED);
                case "E1 again" -> {
                    assertThat(first).hasStatus(201);
                    assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true");
                    assertThat(body(retry)).isEqualTo(body(first));
                }
                default -> throw new IllegalArgumentException(outcome);
            }
            JsonNode t1Entry = body(retry);
            assertThat(t1Entry.required("postings")).hasSize(2);
            assertPosting(t1Entry, holders.get("Anna"), -5000L, 0L);
            assertPosting(t1Entry, holders.get("John"), 5000L, 5000L);
            // Booked once.
            assertThat(balance(holders.get("Anna"))).isEqualTo(0L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
        }

        private MvcTestResult sendWithoutIdentity(String sourceId, String kind, List<Posting> postings,
                Map<String, Holder> holders) {
            List<Map<String, Object>> body = postings.stream()
                    .<Map<String, Object>>map(posting -> Map.of("accountId", holders.get(posting.holder()).accountId(),
                            "amountMinor", posting.amountMinor(), "currency", posting.currency()))
                    .toList();
            return mvc.post().uri("/internal/bookings")
                    .header(IDEMPOTENCY_KEY, sourceId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("kind", kind, "postings", body)))
                    .exchange();
        }

        private void assertProblem(MvcTestResult response, int status, String code) {
            assertThat(response).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(body(response).path("code").asString()).isEqualTo(code);
        }

    }

    @Nested
    @DisplayName("Rule 7: Must let a bank officer put the first money into a customer account from SETTLEMENT")
    class Rule7 {

        // SETTLEMENT and FEE are shared by every test and nothing rolls back, so only their change is known. Where an entry
        // debits Anna, she holds 100.00 EUR first, so a refusal is about who may book it, not about her funds. The last row
        // of the spec, "a service or a customer without the officer's permission", is one row for each.
        @ParameterizedTest(name = "{0}: {2}: {4}")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks                                  | Anna holds | entry, in minor units                         | Anna after | outcome
                bank officer                                | 0          | SETTLEMENT -10000 EUR, Anna +10000 EUR        | 10000      | booked; Anna 100.00 EUR, SETTLEMENT −100.00 EUR
                bank officer                                | 10000      | Anna -10000 EUR, SETTLEMENT +10000 EUR        | 0          | booked; money taken back, Anna 0.00 EUR
                bank officer                                | 10000      | Anna -10000 EUR, John +10000 EUR              | 10000      | refused: "missing permission", an officer books only between SETTLEMENT and a customer account; nothing booked
                bank officer                                | 10000      | SETTLEMENT +5000 EUR, Anna -10000 EUR, John +5000 EUR | 10000 | refused: "missing permission"; money would move between customers; nothing booked
                bank officer                                | 0          | SETTLEMENT -10000 EUR, FEE +10000 EUR         | 0          | refused: "missing permission"; FEE is not a customer account; nothing booked
                bank officer                                | 0          | SETTLEMENT -20000 EUR, Anna +10000 EUR, John +10000 EUR | 0 | refused: "missing permission"; one customer per entry; nothing booked
                a service without the officer's permission  | 0          | SETTLEMENT -10000 EUR, Anna +10000 EUR        | 0          | refused: "missing permission"; nothing booked
                a customer without the officer's permission | 0          | SETTLEMENT -10000 EUR, Anna +10000 EUR        | 0          | refused: "missing permission"; nothing booked
                """)
        void letsAnOfficerBookOnlyBetweenSettlementAndOneCustomer(String whoAsks, long annaHolds, String entry,
                long annaAfter, String outcome) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            holders.put("SETTLEMENT", new Holder(null, internalAccountId("SETTLEMENT", "EUR")));
            if (annaHolds > 0) {
                fundFromSettlement(holders.get("Anna").accountId(), annaHolds, "EUR");
            }
            Map<String, Long> before = balances(holders);
            List<Posting> sent = postings(entry);

            MvcTestResult response = switch (whoAsks) {
                case "bank officer" -> bookAsOfficer(sent, holders);
                case "a service without the officer's permission" -> book(UUID.randomUUID().toString(), sent, holders);
                case "a customer without the officer's permission" -> send(
                        TestTokens.tokenFor(holders.get("Anna").customerId()), UUID.randomUUID().toString(), "FIRST_MONEY",
                        sent, holders);
                default -> throw new IllegalArgumentException(whoAsks);
            };

            assertThat(balance(holders.get("Anna"))).isEqualTo(annaAfter);
            if (outcome.startsWith("booked")) {
                assertThat(response).hasStatus(201).doesNotContainHeader(REPLAYED);
                JsonNode booked = body(response);
                assertIsEntryId(booked);
                assertThat(booked.required("postings")).hasSize(sent.size());
                assertThat(posting(booked, holders.get("Anna")).required("balanceAfterMinor").longValue())
                    .isEqualTo(annaAfter);
                // Every posting of the entry, and each account moved by exactly its posting.
                for (Posting posting : sent) {
                    Holder holder = holders.get(posting.holder());
                    assertThat(posting(booked, holder).required("amountMinor").longValue()).isEqualTo(posting.amountMinor());
                    assertThat(balance(holder) - before.get(posting.holder())).isEqualTo(posting.amountMinor());
                }
            }
            else {
                assertMissingPermission(response);
                // Nothing booked: every balance is unchanged.
                assertThat(balances(holders)).isEqualTo(before);
            }
        }

        @Test
        @DisplayName("Counter-example: The one where a bank officer funds Anna's closed account. It is refused as \"account "
                + "closed\" (`close-account.md` Rule 3).")
        void refusesToFundAClosedAccount() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("SETTLEMENT", new Holder(null, internalAccountId("SETTLEMENT", "EUR")));
            close(holders.get("Anna"));
            Map<String, Long> before = balances(holders);

            MvcTestResult response = bookAsOfficer(postings("SETTLEMENT -10000 EUR, Anna +10000 EUR"), holders);

            assertRefused(response, "ACCOUNT_CLOSED");
            assertThat(balances(holders)).isEqualTo(before);
        }

        @Test
        @DisplayName("The officer's own request id makes a retry safe, as in Rule 5.")
        void booksAnOfficersRetryOnce() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("SETTLEMENT", new Holder(null, internalAccountId("SETTLEMENT", "EUR")));
            long settlementBefore = balance(holders.get("SETTLEMENT"));
            String officer = TestTokens.officerTokenFor(UUID.randomUUID().toString());
            String f1 = UUID.randomUUID().toString();
            List<Posting> sent = postings("SETTLEMENT -10000 EUR, Anna +10000 EUR");

            MvcTestResult first = send(officer, f1, "FIRST_MONEY", sent, holders);
            MvcTestResult retry = send(officer, f1, "FIRST_MONEY", sent, holders);

            assertThat(first).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true");
            assertThat(body(retry)).isEqualTo(body(first));
            assertThat(body(first).required("postings")).hasSize(2);
            assertPosting(body(first), holders.get("Anna"), 10000L, 10000L);
            assertThat(posting(body(first), holders.get("SETTLEMENT")).required("amountMinor").longValue())
                .isEqualTo(-10000L);
            // Booked once.
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("SETTLEMENT")) - settlementBefore).isEqualTo(-10000L);
        }

        // Each booker sends an entry it could book under its own kind, so the kind is the only reason to refuse.
        @ParameterizedTest(name = "{0} asks for {1}")
        @DisplayName("Q21: A service asking for the first money, or an officer asking for a transfer, is refused as \"missing "
                + "permission\"")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks   | kind        | entry, in minor units
                a service    | FIRST_MONEY | Anna -5000 EUR, John +5000 EUR
                bank officer | TRANSFER    | SETTLEMENT -10000 EUR, Anna +10000 EUR
                """)
        void refusesAKindThatIsNotTheBookersOwn(String whoAsks, String kind, String entry) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("SETTLEMENT", new Holder(null, internalAccountId("SETTLEMENT", "EUR")));
            fundFromSettlement(holders.get("Anna").accountId(), 5000, "EUR");
            Map<String, Long> before = balances(holders);
            String token = whoAsks.equals("a service") ? TestTokens.serviceTokenFor(TRANSFERS_SERVICE)
                    : TestTokens.officerTokenFor(UUID.randomUUID().toString());

            MvcTestResult response = send(token, UUID.randomUUID().toString(), kind, postings(entry), holders);

            assertMissingPermission(response);
            assertThat(balances(holders)).isEqualTo(before);
        }

        private void assertMissingPermission(MvcTestResult response) {
            assertThat(response).hasStatus(403).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(body(response).path("code").asString()).isEqualTo("MISSING_PERMISSION");
        }

    }

    /** A business rejection: no entry in the answer (Q18). */
    private void assertRefused(MvcTestResult response, String code) {
        assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode problem = body(response);
        assertThat(problem.path("code").asString()).isEqualTo(code);
        assertThat(problem.has("id")).isFalse();
        assertThat(problem.has("postings")).isFalse();
    }

    /** The customer closes their own empty account through the public API (`close-account.md`). */
    private void close(Holder holder) {
        MvcTestResult closed = mvc.post().uri("/api/v1/accounts/{id}/close", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .exchange();
        assertThat(closed).hasStatus(200);
    }

    /** One line of a spec table: who is posted to, and the signed amount in minor units. */
    private record Posting(String holder, long amountMinor, String currency) {
    }

    /** An account the test books to. A customer's has its owner; an internal one (FEE, SETTLEMENT) has none. */
    private record Holder(String customerId, String accountId) {
    }

    /** Reads {@code "Anna -5000 EUR, John +5000 EUR"}; {@code none} is an entry without postings. */
    private static List<Posting> postings(String table) {
        if (table.equals("none")) {
            return List.of();
        }
        List<Posting> postings = new ArrayList<>();
        for (String line : table.split(", ")) {
            String[] parts = line.trim().split(" ");
            postings.add(new Posting(parts[0], Long.parseLong(parts[1]), parts[2]));
        }
        return postings;
    }

    private Holder openCustomerAccount(String currency) {
        return openAccount(UUID.randomUUID().toString(), currency);
    }

    /** The customer opens another account of their own through the public API (`open-account.md`). */
    private Holder openAccount(String customerId, String currency) {
        MvcTestResult opened = mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"currency": "%s"}""".formatted(currency))
                .exchange();
        assertThat(opened).hasStatus(201);
        return new Holder(customerId, body(opened).required("id").asString());
    }

    /**
     * The first money: a bank officer books it from SETTLEMENT through the same command (Rule 7, Q12). More than one posting
     * may move takes more than one booking (Q14).
     */
    private void fundFromSettlement(String accountId, long amountMinor, String currency) {
        for (long left = amountMinor; left > 0; left -= LARGEST_POSTING_MINOR) {
            fundOnceFromSettlement(accountId, Math.min(left, LARGEST_POSTING_MINOR), currency);
        }
    }

    private void fundOnceFromSettlement(String accountId, long amountMinor, String currency) {
        String settlement = internalAccountId("SETTLEMENT", currency);
        MvcTestResult funded = mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.officerTokenFor(UUID.randomUUID().toString()))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "FIRST_MONEY", "postings", List.of(
                        Map.of("accountId", settlement, "amountMinor", -amountMinor, "currency", currency),
                        Map.of("accountId", accountId, "amountMinor", amountMinor, "currency", currency)))))
                .exchange();
        assertThat(funded).hasStatus(201);
    }

    /** Books a transfer as {@code transfers-service}, with {@code sourceId} as its own id for the booking (Rule 5). */
    private MvcTestResult book(String sourceId, List<Posting> postings, Map<String, Holder> holders) {
        return send(TestTokens.serviceTokenFor(TRANSFERS_SERVICE), sourceId, "TRANSFER", postings, holders);
    }

    /** Books as a bank officer, the only caller who books to or from SETTLEMENT (Rule 7). */
    private MvcTestResult bookAsOfficer(List<Posting> postings, Map<String, Holder> holders) {
        return send(TestTokens.officerTokenFor(UUID.randomUUID().toString()), UUID.randomUUID().toString(), "FIRST_MONEY",
                postings, holders);
    }

    private MvcTestResult send(String token, String sourceId, String kind, List<Posting> postings,
            Map<String, Holder> holders) {
        List<Map<String, Object>> body = postings.stream()
                .<Map<String, Object>>map(posting -> Map.of("accountId", holders.get(posting.holder()).accountId(),
                        "amountMinor", posting.amountMinor(), "currency", posting.currency()))
                .toList();
        return mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(IDEMPOTENCY_KEY, sourceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", kind, "postings", body)))
                .exchange();
    }

    /** Internal accounts are created by a migration (Q5); a caller finds them by kind and currency. */
    private String internalAccountId(String kind, String currency) {
        MvcTestResult response = mvc.get().uri("/internal/accounts?kind={kind}&currency={currency}", kind, currency)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .exchange();
        assertThat(response).hasStatus(200);
        JsonNode items = body(response).required("items");
        assertThat(items).isNotEmpty();
        return items.get(0).required("id").asString();
    }

    private Map<String, Long> balances(Map<String, Holder> holders) {
        Map<String, Long> balances = new LinkedHashMap<>();
        holders.forEach((name, holder) -> balances.put(name, balance(holder)));
        return balances;
    }

    /** A customer reads their own account; an internal account is read on the internal network. */
    private long balance(Holder holder) {
        String token = holder.customerId() == null ? TestTokens.serviceTokenFor(TRANSFERS_SERVICE)
                : TestTokens.tokenFor(holder.customerId());
        String path = holder.customerId() == null ? "/internal/accounts/{id}" : "/api/v1/accounts/{id}";
        MvcTestResult response = mvc.get().uri(path, holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
    }

    /** The entry id is chosen by the ledger, so only its form is known. */
    private static void assertIsEntryId(JsonNode entry) {
        String id = entry.required("id").asString();
        assertThat(UUID.fromString(id).toString()).isEqualTo(id);
    }

    private static void assertPosting(JsonNode entry, Holder holder, long amountMinor, long balanceAfterMinor) {
        JsonNode posting = posting(entry, holder);
        assertThat(posting.required("amountMinor").longValue()).isEqualTo(amountMinor);
        assertThat(posting.required("currency").asString()).isEqualTo("EUR");
        assertThat(posting.required("balanceAfterMinor").longValue()).isEqualTo(balanceAfterMinor);
    }

    /** The one posting of the entry on the holder's account. */
    private static JsonNode posting(JsonNode entry, Holder holder) {
        List<JsonNode> onAccount = new ArrayList<>();
        for (JsonNode posting : entry.required("postings")) {
            if (posting.required("accountId").asString().equals(holder.accountId())) {
                onAccount.add(posting);
            }
        }
        assertThat(onAccount).hasSize(1);
        return onAccount.getFirst();
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

}
