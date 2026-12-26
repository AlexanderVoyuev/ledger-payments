 package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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
 * Acceptance tests for {@code docs/specs/reverse-journal-entry.md}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class ReverseJournalEntryIT {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Marks an answer as the repeat of an earlier one (web-rules.md). */
    private static final String REPLAYED = "Idempotent-Replayed";

    /** The service that books and reverses transfers; it signs in as itself (Q10). */
    private static final String TRANSFERS_SERVICE = "transfers-service";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final MovableClock clock;

    ReverseJournalEntryIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired MovableClock clock) {
        this.mvc = mvc;
        this.json = json;
        this.clock = clock;
    }

    @Nested
    @DisplayName("Rule 1: Must book a reversal as the exact mirror of the original entry")
    class Rule1 {

        // Amounts are in minor units. Tests share the FEE account, so its balance is counted from before the transfer.
        @ParameterizedTest(name = "Anna held {0}; {1} is reversed as {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # Anna held | original entry                   | reversal                         | balances afterwards
                10000       | Anna -5050, John +5000, FEE +50  | Anna +5050, John -5000, FEE -50  | Anna 10000, John 0, FEE 0
                # Anna held less than the fee and sent everything, so there was no fee (send-transfer.md Q7)
                30          | Anna -30, John +30               | Anna +30, John -30               | Anna 30, John 0
                """)
        void booksTheExactMirrorOfTheOriginalEntry(long annaHeld, String original, String reversal, String balances) {
            Map<String, Holder> holders = annaJohnAndFee();
            Holder fee = holders.get("FEE");
            fundFromSettlement(holders.get("Anna"), annaHeld);
            long feeBefore = internalBalance(fee);
            String transferId = UUID.randomUUID().toString();
            MvcTestResult booked = book(transferId, original, holders);
            assertThat(booked).hasStatus(201);

            MvcTestResult reversed = reverse(transferId);

            assertThat(reversed).hasStatus(201);
            assertThat(body(reversed).required("id").asString()).isNotEqualTo(body(booked).required("id").asString());
            assertThat(postings(reversed)).containsExactlyInAnyOrderElementsOf(expectedPostings(reversal, holders));
            Map<String, Long> expected = amounts(balances);
            assertThat(balance(holders.get("Anna"))).isEqualTo(expected.get("Anna"));
            assertThat(balance(holders.get("John"))).isEqualTo(expected.get("John"));
            // The row without a fee names no FEE balance: that account must not move at all.
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(expected.getOrDefault("FEE", 0L));
        }

        // Two transfers of 50.00 EUR with their fees cost 101.00 EUR, so Anna holds that here instead of 100.00 EUR.
        @Test
        @DisplayName("Counter-example: The one where Anna sent a second transfer T2 with the same amounts. Reversing T1 leaves T2 "
                + "as it is: Anna +50.50, John −50.00, FEE −0.50 is booked once, not twice.")
        void leavesASecondTransferOfTheSameAmountsAsItIs() {
            Map<String, Holder> holders = annaJohnAndFee();
            Holder fee = holders.get("FEE");
            fundFromSettlement(holders.get("Anna"), 10100);
            long feeBefore = internalBalance(fee);
            String t1 = UUID.randomUUID().toString();
            String t2 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            assertThat(book(t2, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult reversed = reverse(t1);

            assertThat(reversed).hasStatus(201);
            assertThat(postings(reversed)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            assertThat(balance(holders.get("Anna"))).isEqualTo(5050L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(50L);
        }

    }

    @Nested
    @DisplayName("Rule 2: Must never change the original entry")
    class Rule2 {

        @Test
        @DisplayName("The one where Anna reads her history after T1 is reversed. Newest first: +50.50 EUR, balance 100.00, kind "
                + "\"reversal\", T1; then −50.50 EUR, balance 49.50, kind \"transfer\", T1, exactly as it was shown before the "
                + "reversal.")
        void showsTheReversalAboveTheUnchangedOriginalLine() {
            Map<String, Holder> holders = annaJohnAndFee();
            Holder anna = holders.get("Anna");
            fundFromSettlement(anna, 10000);
            String t1 = UUID.randomUUID().toString();
            MvcTestResult booked = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            assertThat(booked).hasStatus(201);
            List<JsonNode> before = history(anna);
            // The transfer, and the first money below it.
            assertThat(before).hasSize(2);
            assertLine(before.getFirst(), booked, -5050L, 4950L, "TRANSFER", t1);

            MvcTestResult reversed = reverse(t1);

            assertThat(reversed).hasStatus(201);
            List<JsonNode> after = history(anna);
            assertThat(after).hasSize(3);
            assertLine(after.getFirst(), reversed, 5050L, 10000L, "REVERSAL", t1);
            // Every field of the older lines is as it was shown before the reversal.
            assertThat(after.subList(1, 3)).containsExactlyElementsOf(before);
            // The reversal has its own entry and its own time; it is never dated back to the original.
            assertThat(after.getFirst().required("entryId").asString())
                    .isNotEqualTo(before.getFirst().required("entryId").asString());
            assertThat(bookedAt(after.getFirst())).isAfter(bookedAt(before.getFirst()));
        }

        // John sends Maria 0.01 EUR, so he holds 49.99 EUR and the reversal of T1 is refused (Rule 3).
        @Test
        @DisplayName("Counter-example: The one where a reversal is refused (Rule 3). It leaves no line: Anna's and John's "
                + "histories are unchanged.")
        void leavesNoLineForARefusedReversal() {
            Map<String, Holder> holders = annaJohnAndFee();
            holders.put("Maria", openCustomerAccount());
            Holder anna = holders.get("Anna");
            Holder john = holders.get("John");
            Holder fee = holders.get("FEE");
            fundFromSettlement(anna, 10000);
            long feeBefore = internalBalance(fee);
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "John -1, Maria +1", holders)).hasStatus(201);
            List<JsonNode> annasBefore = history(anna);
            List<JsonNode> johnsBefore = history(john);
            assertThat(annasBefore).hasSize(2);
            assertThat(johnsBefore).hasSize(2);

            MvcTestResult refused = reverse(t1);

            assertThat(refused).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(refused).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_FUNDS");
            assertThat(history(anna)).containsExactlyElementsOf(annasBefore);
            assertThat(history(john)).containsExactlyElementsOf(johnsBefore);
            assertThat(balance(anna)).isEqualTo(4950L);
            assertThat(balance(john)).isEqualTo(4999L);
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(50L);
        }

        /** A line shows its posting, and the entry and the time that the booking answered with. */
        private void assertLine(JsonNode line, MvcTestResult entry, long amountMinor, long balanceAfterMinor, String kind,
                String transferId) {
            assertThat(line.required("amountMinor").longValue()).isEqualTo(amountMinor);
            assertThat(line.required("currency").asString()).isEqualTo("EUR");
            assertThat(line.required("balanceAfterMinor").longValue()).isEqualTo(balanceAfterMinor);
            assertThat(line.required("kind").asString()).isEqualTo(kind);
            assertThat(line.path("transferId").asString()).isEqualTo(transferId);
            assertThat(line.required("entryId").asString()).isEqualTo(body(entry).required("id").asString());
            assertThat(bookedAt(line)).isEqualTo(bookedAt(body(entry)));
        }

        private Instant bookedAt(JsonNode lineOrEntry) {
            return Instant.parse(lineOrEntry.required("bookedAt").asString());
        }

    }

    @Nested
    @DisplayName("Rule 3: Must refuse a reversal that takes a customer account below zero")
    class Rule3 {

        // Amounts are in minor units; FEE is counted from before T1. For 49.99 EUR, John first sends Maria 0.01 EUR.
        @ParameterizedTest(name = "John holds {0}: {1}; {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # John holds | outcome            | balances afterwards
                # exactly enough
                5000         | reversed           | Anna 10000, John 0, FEE 0
                # one minor unit short: nothing booked
                4999         | insufficient funds | Anna 4950, John 4999, FEE 50
                """)
        void reversesOnlyWhatJohnStillHolds(long johnHolds, String outcome, String balances) {
            Map<String, Holder> holders = annaJohnMariaAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            if (johnHolds == 4999) {
                assertThat(book(UUID.randomUUID().toString(), "John -1, Maria +1", holders)).hasStatus(201);
            }
            assertThat(balance(holders.get("John"))).isEqualTo(johnHolds);

            MvcTestResult response = reverse(t1);

            if (outcome.equals("reversed")) {
                assertThat(response).hasStatus(201);
                assertThat(postings(response)).containsExactlyInAnyOrderElementsOf(
                        expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            }
            else {
                assertRefusedAsInsufficientFunds(response);
            }
            Map<String, Long> expected = amounts(balances);
            assertThat(balance(holders.get("Anna"))).isEqualTo(expected.get("Anna"));
            assertThat(balance(holders.get("John"))).isEqualTo(expected.get("John"));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(expected.get("FEE"));
        }

        @Test
        @DisplayName("The one where John holds 50.00 EUR, and the reversal of T1 and his own transfer to Maria (John −50.00, "
                + "Maria +49.50, FEE +0.50) arrive at the same moment. One is booked and the other is refused as "
                + "\"insufficient funds\". John ends at 0.00 EUR, never below.")
        void booksOnlyOneOfTheReversalAndJohnsOwnTransferAtTheSameMoment() throws Exception {
            Map<String, Holder> holders = annaJohnMariaAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult reversal;
            MvcTestResult transfer;
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
                Future<MvcTestResult> reversalSent = callers.submit(() -> {
                    start.await();
                    return reverse(t1);
                });
                Future<MvcTestResult> transferSent = callers.submit(() -> {
                    start.await();
                    return book(UUID.randomUUID().toString(), "John -5000, Maria +4950, FEE +50", holders);
                });
                start.countDown();
                reversal = reversalSent.get(30, SECONDS);
                transfer = transferSent.get(30, SECONDS);
            }

            if (balance(holders.get("Maria")) == 0) {
                assertThat(reversal).hasStatus(201);
                assertThat(postings(reversal)).containsExactlyInAnyOrderElementsOf(
                        expectedPostings("Anna +5050, John -5000, FEE -50", holders));
                assertRefusedAsInsufficientFunds(transfer);
                assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
                assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(0L);
            }
            else {
                assertThat(transfer).hasStatus(201);
                assertThat(postings(transfer)).containsExactlyInAnyOrderElementsOf(
                        expectedPostings("John -5000, Maria +4950, FEE +50", holders));
                assertRefusedAsInsufficientFunds(reversal);
                assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
                assertThat(balance(holders.get("Maria"))).isEqualTo(4950L);
                // The fees of T1 and of John's transfer.
                assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(100L);
            }
            assertThat(balance(holders.get("John"))).isEqualTo(0L);
        }

        // John's payment to Maria and hers to him carry no fee here, so that only the amounts the spec names move.
        @Test
        @DisplayName("Counter-example: The one where John spent the 50.00 EUR but later received 80.00 EUR from Maria. The "
                + "reversal is booked and John keeps 30.00 EUR: what counts is his balance now, not whether it is the same "
                + "money.")
        void reversesFromMoneyJohnReceivedLater() {
            Map<String, Holder> holders = annaJohnMariaAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            fundFromSettlement(holders.get("Maria"), 8000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "John -5000, Maria +5000", holders)).hasStatus(201);
            assertThat(balance(holders.get("John"))).isEqualTo(0L);
            assertThat(book(UUID.randomUUID().toString(), "Maria -8000, John +8000", holders)).hasStatus(201);

            MvcTestResult reversed = reverse(t1);

            assertThat(reversed).hasStatus(201);
            assertThat(postings(reversed)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("John"))).isEqualTo(3000L);
            assertThat(balance(holders.get("Maria"))).isEqualTo(5000L);
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 4: Must refuse a reversal that touches a closed account")
    class Rule4 {

        // Whoever closes their account first empties it by sending everything to Maria. Amounts are in minor units; FEE is
        // counted from before T1.
        @ParameterizedTest(name = "{0}''s account closed: {2}; {3}")
        @CsvSource(delimiter = '|', textBlock = """
                # closed | emptied by              | refused as     | balances: nothing booked
                Anna     | Anna -4950, Maria +4950 | ACCOUNT_CLOSED | Anna 0, John 5000, Maria 4950, FEE 50
                # John's 0.00 EUR would refuse it too, but the reason given is "account closed", not "insufficient funds"
                John     | John -5000, Maria +5000 | ACCOUNT_CLOSED | Anna 4950, John 0, Maria 5000, FEE 50
                """)
        void refusesAReversalThatTouchesAClosedAccount(String closed, String emptiedBy, String code, String balances) {
            Map<String, Holder> holders = annaJohnMariaAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), emptiedBy, holders)).hasStatus(201);
            close(holders.get(closed));

            MvcTestResult refused = reverse(t1);

            assertThat(refused).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(refused).bodyJson().extractingPath("$.code").isEqualTo(code);
            Map<String, Long> expected = amounts(balances);
            assertThat(balance(holders.get("Anna"))).isEqualTo(expected.get("Anna"));
            assertThat(balance(holders.get("John"))).isEqualTo(expected.get("John"));
            assertThat(balance(holders.get("Maria"))).isEqualTo(expected.get("Maria"));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(expected.get("FEE"));
        }

        // The ledger never learns that the answer was lost: the test keeps it only to compare the retry's answer with it.
        @Test
        @DisplayName("Counter-example: The one where T1 was reversed but the answer was lost, and John, now at 0.00 EUR, closed "
                + "his account. The retry gets the existing reversal, not \"account closed\" (as in `close-account.md` Rule 3).")
        void answersARetryWithTheExistingReversalAfterJohnClosedHisAccount() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            MvcTestResult lost = reverse(t1);
            assertThat(lost).hasStatus(201).doesNotContainHeader(REPLAYED);
            close(holders.get("John"));

            MvcTestResult retry = reverse(t1);

            assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true");
            assertThat(postings(retry)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            // The same entry, with its id, its time and the balances after it.
            assertThat(body(retry)).isEqualTo(body(lost));
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("John"))).isEqualTo(0L);
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 5: Must reverse a transfer at most once")
    class Rule5 {

        // Anna sent T1 and T2 with the same amounts, so John and FEE hold enough to reverse T1 twice: a second reversal
        // would go through rather than be refused for lack of funds. Amounts are in minor units.
        @ParameterizedTest(name = "reverse T1 {0}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # reverse T1                          | later | outcome            | balances afterwards
                the first time                        |       | booked as E2       | Anna 5050, John 5000, FEE 50
                again, a retry                        | PT0S  | E2 again, a repeat | Anna 5050, John 5000, FEE 50
                again, a second request days later    | P3D   | E2 again, a repeat | Anna 5050, John 5000, FEE 50
                """)
        void reversesATransferAtMostOnce(String request, Duration later, String outcome, String balances) {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10100);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            MvcTestResult e1 = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            assertThat(e1).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult e2 = reverse(t1);
            MvcTestResult answer = e2;
            if (later != null) {
                clock.moveForward(later);
                answer = reverse(t1);
            }

            assertThat(e2).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(body(e2).required("id").asString()).isNotEqualTo(body(e1).required("id").asString());
            assertThat(answer).hasStatus(201);
            assertThat(postings(answer)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            if (outcome.equals("E2 again, a repeat")) {
                assertThat(answer).hasHeader(REPLAYED, "true");
                assertThat(body(answer)).isEqualTo(body(e2));
            }
            Map<String, Long> expected = amounts(balances);
            assertThat(balance(holders.get("Anna"))).isEqualTo(expected.get("Anna"));
            assertThat(balance(holders.get("John"))).isEqualTo(expected.get("John"));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(expected.get("FEE"));
        }

        // As above, T2 leaves enough for a second reversal to go through.
        @Test
        @DisplayName("The one where two requests to reverse T1 arrive at the same moment. One entry is booked, and both get E2.")
        void reversesOnceWhenTwoRequestsArriveAtTheSameMoment() throws Exception {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10100);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            List<MvcTestResult> answers = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
                Callable<MvcTestResult> request = () -> {
                    start.await();
                    return reverse(t1);
                };
                List<Future<MvcTestResult>> sent = List.of(callers.submit(request), callers.submit(request));
                start.countDown();
                for (Future<MvcTestResult> answer : sent) {
                    answers.add(answer.get(30, SECONDS));
                }
            }

            assertThat(answers.get(0)).hasStatus(201);
            assertThat(answers.get(1)).hasStatus(201);
            assertThat(postings(answers.get(0))).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            // Both get E2: the same answer, one of them marked as the repeat.
            assertThat(body(answers.get(1))).isEqualTo(body(answers.get(0)));
            assertThat(answers.stream().filter(answer -> answer.getResponse().getHeader(REPLAYED) != null))
                    .singleElement()
                    .satisfies(repeat -> assertThat(repeat).hasHeader(REPLAYED, "true"));
            // One entry is booked.
            assertThat(balance(holders.get("Anna"))).isEqualTo(5050L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        // Anna holds 100.00 EUR again after the reversal, enough for T1 to be booked a second time.
        @Test
        @DisplayName("The one where T1 is reversed, and the recovery job then retries the booking of T1. It gets E1 again, marked "
                + "as a repeat; the transfer is not booked a second time.")
        void answersARetryOfTheBookingWithTheOriginalEntryAfterTheReversal() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            MvcTestResult e1 = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            assertThat(e1).hasStatus(201);
            assertThat(reverse(t1)).hasStatus(201);

            MvcTestResult retry = book(t1, "Anna -5050, John +5000, FEE +50", holders);

            assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true");
            assertThat(postings(retry)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna -5050, John +5000, FEE +50", holders));
            assertThat(body(retry)).isEqualTo(body(e1));
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("John"))).isEqualTo(0L);
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(0L);
        }

        // John first sends Maria 0.01 EUR, so he holds 49.99 EUR; Maria then sends him 10.00 EUR.
        @Test
        @DisplayName("Counter-example: The one where the reversal of T1 is refused because John holds 49.99 EUR. He then receives "
                + "10.00 EUR, and the reversal is retried. It is booked, because a refused booking is not remembered "
                + "(`book-journal-entry.md` Q10).")
        void booksARetryOfARefusedReversalOnceJohnHasTheMoney() {
            Map<String, Holder> holders = annaJohnMariaAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            fundFromSettlement(holders.get("Maria"), 1000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "John -1, Maria +1", holders)).hasStatus(201);
            assertRefusedAsInsufficientFunds(reverse(t1));
            assertThat(balance(holders.get("John"))).isEqualTo(4999L);
            assertThat(book(UUID.randomUUID().toString(), "Maria -1000, John +1000", holders)).hasStatus(201);

            MvcTestResult retry = reverse(t1);

            assertThat(retry).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(postings(retry)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("John"))).isEqualTo(999L);
            assertThat(balance(holders.get("Maria"))).isEqualTo(1L);
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 6: Must reverse only a transfer that was booked")
    class Rule6 {

        // In every row T1 is booked, so there is money that a wrong reversal would move. Amounts are in minor units.
        @ParameterizedTest(name = "{0}: {1}; {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # what is to be reversed                             | outcome            | balances afterwards
                T1, booked                                           | reversed           | Anna 10000, John 0, FEE 0
                # nothing to reverse, so nothing is booked
                T9, never booked: unknown                            | nothing to reverse | Anna 4950, John 5000, FEE 50
                T9, never booked: refused when it was sent           | nothing to reverse | Anna 4950, John 5000, FEE 50
                the first money a bank officer put into Anna's account | nothing to reverse | Anna 4950, John 5000, FEE 50
                # T1 is reversed already, and a reversal is final (Q7)
                E2, the reversal of T1                               | nothing to reverse | Anna 10000, John 0, FEE 0
                """)
        void reversesOnlyATransferThatWasBooked(String what, String outcome, String balances) {
            Map<String, Holder> holders = annaJohnAndFee();
            String firstMoney = UUID.randomUUID().toString();
            fundFromSettlement(holders.get("Anna"), 10000, firstMoney);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            String named = switch (what) {
                case "T1, booked" -> t1;
                case "T9, never booked: unknown" -> UUID.randomUUID().toString();
                case "T9, never booked: refused when it was sent" -> {
                    // Anna holds 49.50 EUR, not the 50.50 EUR that T9 takes.
                    String t9 = UUID.randomUUID().toString();
                    assertRefusedAsInsufficientFunds(book(t9, "Anna -5050, John +5000, FEE +50", holders));
                    yield t9;
                }
                case "the first money a bank officer put into Anna's account" -> firstMoney;
                case "E2, the reversal of T1" -> {
                    MvcTestResult e2 = reverse(t1);
                    assertThat(e2).hasStatus(201);
                    yield body(e2).required("id").asString();
                }
                default -> throw new IllegalArgumentException(what);
            };

            MvcTestResult response = reverse(named);

            if (outcome.equals("reversed")) {
                assertThat(response).hasStatus(201);
                assertThat(postings(response)).containsExactlyInAnyOrderElementsOf(
                        expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            }
            else {
                assertRefusedAsNothingToReverse(response);
            }
            assertBalances(balances, holders, feeBefore);
        }

        @Test
        @DisplayName("Counter-example: The one where T1 was booked two years ago. It is still reversed, if John has the money (Q8).")
        void reversesATransferBookedTwoYearsAgo() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            clock.moveForward(Duration.ofDays(2 * 365));

            MvcTestResult reversed = reverse(t1);

            assertThat(reversed).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(postings(reversed)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            assertBalances("Anna 10000, John 0, FEE 0", holders, feeBefore);
        }

        // Through the API the test cannot hold T1's booking half done; it sends both at the same moment and checks the rule
        // whichever comes first. T1 itself is always booked.
        @Test
        @DisplayName("The one where the reversal of T1 arrives while T1 is still being booked. Either T1 is booked first and then "
                + "reversed, or the reversal is refused as \"nothing to reverse\" and can be retried. Never a reversal without "
                + "its original.")
        void neverReversesATransferBeforeItIsBooked() throws Exception {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();

            MvcTestResult booked;
            MvcTestResult reversal;
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
                Future<MvcTestResult> bookingSent = callers.submit(() -> {
                    start.await();
                    return book(t1, "Anna -5050, John +5000, FEE +50", holders);
                });
                Future<MvcTestResult> reversalSent = callers.submit(() -> {
                    start.await();
                    return reverse(t1);
                });
                start.countDown();
                booked = bookingSent.get(30, SECONDS);
                reversal = reversalSent.get(30, SECONDS);
            }

            assertThat(booked).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(postings(booked)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna -5050, John +5000, FEE +50", holders));
            if (balance(holders.get("John")) == 5000L) {
                assertRefusedAsNothingToReverse(reversal);
                assertBalances("Anna 4950, John 5000, FEE 50", holders, feeBefore);
                reversal = reverse(t1);
            }
            assertThat(reversal).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(postings(reversal)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            assertBalances("Anna 10000, John 0, FEE 0", holders, feeBefore);
        }

    }

    @Nested
    @DisplayName("Rule 7: Must reverse only for the service that booked the transfer")
    class Rule7 {

        // T1 is booked by transfers-service and John holds the money, so a refusal is about who asks. The callers without
        // the permission carry the name transfers-service wherever they can, so only the permission refuses them. "A
        // customer, or a service without permission" and "no identity, or an invalid one" are one row each way.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks to reverse T1                                                               | outcome            | balances afterwards
                transfers-service, which booked T1, with its own identity                              | reversed           | Anna 10000, John 0, FEE 0
                # it has no T1 of its own
                another service with permission to book, which did not book T1                         | nothing to reverse | Anna 4950, John 5000, FEE 50
                a bank officer, directly at the ledger                                                 | missing permission | Anna 4950, John 5000, FEE 50
                a customer                                                                             | missing permission | Anna 4950, John 5000, FEE 50
                a service without permission to book                                                   | missing permission | Anna 4950, John 5000, FEE 50
                a caller whose identity carries both the permission to book and the officer's permission | missing permission | Anna 4950, John 5000, FEE 50
                no identity                                                                            | not signed in      | Anna 4950, John 5000, FEE 50
                an invalid identity                                                                    | not signed in      | Anna 4950, John 5000, FEE 50
                """)
        void reversesOnlyForTheServiceThatBookedTheTransfer(String whoAsks, String outcome, String balances) {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            String token = switch (whoAsks) {
                case "transfers-service, which booked T1, with its own identity" ->
                    TestTokens.serviceTokenFor(TRANSFERS_SERVICE);
                case "another service with permission to book, which did not book T1" ->
                    TestTokens.serviceTokenFor("payouts-service");
                case "a bank officer, directly at the ledger" -> TestTokens.officerTokenFor(UUID.randomUUID().toString());
                case "a customer" -> TestTokens.tokenFor(holders.get("Anna").customerId());
                case "a service without permission to book" -> TestTokens.transfersOnlyTokenFor(TRANSFERS_SERVICE);
                case "a caller whose identity carries both the permission to book and the officer's permission" ->
                    TestTokens.serviceAndOfficerTokenFor(TRANSFERS_SERVICE);
                case "no identity" -> null;
                case "an invalid identity" -> TestTokens.tokenSignedByAnotherKeyFor(TRANSFERS_SERVICE);
                default -> throw new IllegalArgumentException(whoAsks);
            };

            MvcTestResult response = reverseAs(token, t1);

            switch (outcome) {
                case "reversed" -> {
                    assertThat(response).hasStatus(201).doesNotContainHeader(REPLAYED);
                    assertThat(postings(response)).containsExactlyInAnyOrderElementsOf(
                            expectedPostings("Anna +5050, John -5000, FEE -50", holders));
                }
                case "nothing to reverse" -> assertRefusedAsNothingToReverse(response);
                case "missing permission" -> assertProblem(response, 403, "MISSING_PERMISSION");
                case "not signed in" -> assertProblem(response, 401, "UNAUTHENTICATED");
                default -> throw new IllegalArgumentException(outcome);
            }
            assertBalances(balances, holders, feeBefore);
        }

        // transfers-service reverses with its own identity, never with the officer's, so the officer's sign-in can have ended
        // long before the retry. Either the first attempt never reached the ledger, or it was booked and its answer was lost.
        @ParameterizedTest(name = "{0}: {1}")
        @DisplayName("The one where the recovery job retries the reversal of T1 hours after the officer who asked for it signed "
                + "out. It is booked, or gets E2 again, because it does not depend on the officer's sign-in.")
        @CsvSource(delimiter = '|', textBlock = """
                # first attempt          | outcome
                never reached the ledger | booked
                booked as E2             | E2 again
                """)
        void reversesForTheRecoveryJobWithoutTheOfficersSignIn(String firstAttempt, String outcome) {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            MvcTestResult first = firstAttempt.equals("booked as E2") ? reverse(t1) : null;
            clock.moveForward(Duration.ofHours(5));

            MvcTestResult retry = reverse(t1);

            switch (outcome) {
                case "booked" -> assertThat(retry).hasStatus(201).doesNotContainHeader(REPLAYED);
                case "E2 again" -> {
                    assertThat(first).hasStatus(201).doesNotContainHeader(REPLAYED);
                    assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true");
                    assertThat(body(retry)).isEqualTo(body(first));
                }
                default -> throw new IllegalArgumentException(outcome);
            }
            assertThat(postings(retry)).containsExactlyInAnyOrderElementsOf(
                    expectedPostings("Anna +5050, John -5000, FEE -50", holders));
            assertBalances("Anna 10000, John 0, FEE 0", holders, feeBefore);
        }

        private void assertProblem(MvcTestResult response, int status, String code) {
            assertThat(response).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(response).bodyJson().extractingPath("$.code").isEqualTo(code);
        }

    }

    /** An account the test books to. A customer's has its owner; an internal one (FEE, SETTLEMENT) has none. */
    private record Holder(String customerId, String accountId) {
    }

    /** One posting of an entry: the account and its signed amount in minor units. */
    private record Posted(String accountId, long amountMinor, String currency) {
    }

    /** Reads {@code "Anna +5050, John -5000, FEE -50"}: each holder's amount or balance in minor units. */
    private static Map<String, Long> amounts(String text) {
        Map<String, Long> amounts = new LinkedHashMap<>();
        for (String part : text.split(", ")) {
            String[] holderAndAmount = part.trim().split(" ");
            amounts.put(holderAndAmount[0], Long.parseLong(holderAndAmount[1]));
        }
        return amounts;
    }

    /** The postings a table row names, all in EUR. */
    private static List<Posted> expectedPostings(String text, Map<String, Holder> holders) {
        List<Posted> postings = new ArrayList<>();
        amounts(text).forEach((holder, amount) -> postings.add(new Posted(holders.get(holder).accountId(), amount, "EUR")));
        return postings;
    }

    private void assertRefusedAsInsufficientFunds(MvcTestResult response) {
        assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_FUNDS");
    }

    private void assertRefusedAsNothingToReverse(MvcTestResult response) {
        assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ENTRY_NOT_FOUND");
    }

    /** Tests share the FEE account, so its balance is counted from {@code feeBefore}. */
    private void assertBalances(String balances, Map<String, Holder> holders, long feeBefore) {
        Map<String, Long> expected = amounts(balances);
        assertThat(balance(holders.get("Anna"))).isEqualTo(expected.get("Anna"));
        assertThat(balance(holders.get("John"))).isEqualTo(expected.get("John"));
        assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(expected.get("FEE"));
    }

    /** Every posting of the entry in the answer. */
    private List<Posted> postings(MvcTestResult entry) {
        List<Posted> postings = new ArrayList<>();
        for (JsonNode posting : body(entry).required("postings")) {
            postings.add(new Posted(posting.required("accountId").asString(), posting.required("amountMinor").longValue(),
                    posting.required("currency").asString()));
        }
        return postings;
    }

    /**
     * Reverses a transfer as {@code transfers-service}. The caller only names the transfer (Q1), by the id it was booked
     * with, which the reversal reuses as its own request id ({@code book-journal-entry.md} Q9).
     */
    private MvcTestResult reverse(String transferId) {
        return reverseAs(TestTokens.serviceTokenFor(TRANSFERS_SERVICE), transferId);
    }

    /** Asks for the reversal with {@code token}; a null token sends no sign-in at all. */
    private MvcTestResult reverseAs(String token, String transferId) {
        var request = mvc.post().uri("/internal/reversals").header(IDEMPOTENCY_KEY, transferId);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return request.exchange();
    }

    /** Books a transfer as {@code transfers-service}, with {@code transferId} as its own id for the booking. */
    private MvcTestResult book(String transferId, String postings, Map<String, Holder> holders) {
        List<Map<String, Object>> body = new ArrayList<>();
        amounts(postings).forEach((holder, amount) -> body.add(
                Map.of("accountId", holders.get(holder).accountId(), "amountMinor", amount, "currency", "EUR")));
        return mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .header(IDEMPOTENCY_KEY, transferId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "TRANSFER", "postings", body)))
                .exchange();
    }

    /** The first money: a bank officer books it from SETTLEMENT ({@code book-journal-entry.md} Rule 7). */
    private void fundFromSettlement(Holder holder, long amountMinor) {
        fundFromSettlement(holder, amountMinor, UUID.randomUUID().toString());
    }

    /** The same, with the officer's own id for the booking. */
    private void fundFromSettlement(Holder holder, long amountMinor, String officersRequestId) {
        String settlement = internalAccountId("SETTLEMENT", "EUR");
        MvcTestResult funded = mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.officerTokenFor(UUID.randomUUID().toString()))
                .header(IDEMPOTENCY_KEY, officersRequestId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "FIRST_MONEY", "postings", List.of(
                        Map.of("accountId", settlement, "amountMinor", -amountMinor, "currency", "EUR"),
                        Map.of("accountId", holder.accountId(), "amountMinor", amountMinor, "currency", "EUR")))))
                .exchange();
        assertThat(funded).hasStatus(201);
    }

    private Map<String, Holder> annaJohnAndFee() {
        Map<String, Holder> holders = new LinkedHashMap<>();
        holders.put("Anna", openCustomerAccount());
        holders.put("John", openCustomerAccount());
        holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
        return holders;
    }

    private Map<String, Holder> annaJohnMariaAndFee() {
        Map<String, Holder> holders = annaJohnAndFee();
        holders.put("Maria", openCustomerAccount());
        return holders;
    }

    /** A new customer opens a EUR account through the public API ({@code open-account.md}). */
    private Holder openCustomerAccount() {
        String customerId = UUID.randomUUID().toString();
        MvcTestResult opened = mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"currency": "EUR"}""")
                .exchange();
        assertThat(opened).hasStatus(201);
        return new Holder(customerId, body(opened).required("id").asString());
    }

    /** The customer closes their own empty account through the public API ({@code close-account.md}). */
    private void close(Holder holder) {
        MvcTestResult closed = mvc.post().uri("/api/v1/accounts/{id}/close", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .exchange();
        assertThat(closed).hasStatus(200);
    }

    /** Internal accounts are created by a migration; a caller finds them by kind and currency. */
    private String internalAccountId(String kind, String currency) {
        MvcTestResult response = mvc.get().uri("/internal/accounts?kind={kind}&currency={currency}", kind, currency)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .exchange();
        assertThat(response).hasStatus(200);
        JsonNode items = body(response).required("items");
        assertThat(items).isNotEmpty();
        return items.get(0).required("id").asString();
    }

    /** The owner reads their own account ({@code open-account.md} Rule 4). */
    private long balance(Holder holder) {
        MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
    }

    /** Every line of the owner's history, newest first, with all its fields ({@code posting-history.md}). */
    private List<JsonNode> history(Holder holder) {
        MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .exchange();
        assertThat(response).hasStatus(200);
        List<JsonNode> lines = new ArrayList<>();
        body(response).required("items").forEach(lines::add);
        return lines;
    }

    /** An internal account's balance. Tests share these accounts, so compare it with the balance before the booking. */
    private long internalBalance(Holder holder) {
        MvcTestResult response = mvc.get().uri("/internal/accounts/{id}", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

}
