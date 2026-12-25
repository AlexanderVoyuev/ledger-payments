package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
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
 * Acceptance tests for {@code docs/specs/posting-history.md}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class PostingHistoryIT {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Marks an answer as the repeat of an earlier one (web-rules.md). */
    private static final String REPLAYED = "Idempotent-Replayed";

    /** The service that books transfers; it signs in as itself (`book-journal-entry.md` Q11). */
    private static final String TRANSFERS_SERVICE = "transfers-service";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    PostingHistoryIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    @Nested
    @DisplayName("Rule 1: Must show every posting on the account, newest first, each with the balance after it")
    class Rule1 {

        // Anna opens a EUR account. A bank officer funds it (SETTLEMENT -100.00, Anna +100.00), then Anna sends 50.00 EUR
        // to John (Anna -50.50, John +50.00, FEE +0.50). Lines are "amount balance-after" in minor units, newest first.
        @ParameterizedTest(name = "{0}: {1}; balance {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # whose history                          | lines, newest first          | balance shown on the account | booked to FEE
                # a new account has no postings (moved here from open-account.md Rule 2)
                Anna's new account, before the funding   | none                         | 0                            | 0
                Anna's, after both bookings              | -5050 4950, +10000 10000     | 4950                         | 50
                John's                                   | +5000 5000                   | 5000                         | 50
                """)
        void showsEveryPostingNewestFirstWithTheBalanceAfterIt(String whose, String lines, long balance, long fee) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
            long feeBefore = internalBalance(holders.get("FEE"));
            if (!whose.equals("Anna's new account, before the funding")) {
                fundFromSettlement(holders.get("Anna"), 10000);
                assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            }
            Holder read = whose.equals("John's") ? holders.get("John") : holders.get("Anna");

            MvcTestResult history = history(read);

            assertThat(history).hasStatus(200);
            assertThat(lines(history)).containsExactlyElementsOf(expectedLines(lines));
            assertThat(balance(read)).isEqualTo(balance);
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(fee);
        }

        @Test
        @DisplayName("The one where Anna reads her history straight after her transfer to John is booked. The −50.50 EUR line is "
                + "already there, and its balance after equals the balance on her account.")
        void showsTheNewLineStraightAfterTheBooking() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult history = history(holders.get("Anna"));

            assertThat(history).hasStatus(200);
            assertThat(lines(history).getFirst()).isEqualTo(new Line(-5050L, 4950L));
            assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(5000L, 5000L));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        @Test
        @DisplayName("The one where Anna sends all 50.50 EUR (Anna −50.50, John +50.00, FEE +0.50). Her newest line shows −50.50 "
                + "EUR and a balance of 0.00 EUR.")
        void showsABalanceOfZeroAfterAnnaSendsEverything() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 5050);
            long feeBefore = internalBalance(holders.get("FEE"));
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult history = history(holders.get("Anna"));

            assertThat(history).hasStatus(200);
            assertThat(lines(history)).containsExactly(new Line(-5050L, 0L), new Line(5050L, 5050L));
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(5000L, 5000L));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        // Through the API the test cannot make T1 claim its id first and lock Anna's account second; it sends both at the
        // same moment and checks the rule in whichever order they were booked: the lines follow the balances, newest first.
        @Test
        @DisplayName("The one where Anna holds 100.00 EUR, and two transfers T1 (Anna −10.00, John +10.00) and T2 (Anna −20.00, "
                + "Maria +20.00) arrive at the same moment. T1 claims its request id first, so its time is earlier, but T2 locks "
                + "Anna's account first and is booked first: T2 leaves 80.00 EUR and T1 70.00 EUR. Her history shows T1 "
                + "(balance 70.00) above T2 (balance 80.00), though T1's time is a moment earlier than T2's.")
        void ordersTheLinesByTheBalanceTheyLeftNotByTheirTime() throws Exception {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            holders.put("Maria", openCustomerAccount("EUR"));
            fundFromSettlement(holders.get("Anna"), 10000);
            List<String> transfers = List.of("Anna -1000, John +1000", "Anna -2000, Maria +2000");

            List<MvcTestResult> responses = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService callers = Executors.newFixedThreadPool(transfers.size())) {
                List<Future<MvcTestResult>> sent = transfers.stream()
                        .map(transfer -> callers.submit(() -> {
                            start.await();
                            return book(UUID.randomUUID().toString(), transfer, holders);
                        }))
                        .toList();
                start.countDown();
                for (Future<MvcTestResult> answer : sent) {
                    responses.add(answer.get(30, SECONDS));
                }
            }
            assertThat(responses.get(0)).hasStatus(201);
            assertThat(responses.get(1)).hasStatus(201);

            MvcTestResult history = history(holders.get("Anna"));

            assertThat(history).hasStatus(200);
            assertThat(lines(history)).isIn(
                    // T2 booked first, then T1
                    List.of(new Line(-1000L, 7000L), new Line(-2000L, 8000L), new Line(10000L, 10000L)),
                    // T1 booked first, then T2
                    List.of(new Line(-2000L, 7000L), new Line(-1000L, 9000L), new Line(10000L, 10000L)));
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(1000L, 1000L));
            assertThat(lines(history(holders.get("Maria")))).containsExactly(new Line(2000L, 2000L));
            assertThat(balance(holders.get("Anna"))).isEqualTo(7000L);
        }

        @Test
        @DisplayName("Counter-example: The one where Anna, holding 49.50 EUR, tries to send another 50.00 EUR and is refused as "
                + "\"insufficient funds\". Her history is unchanged: a refused booking leaves no line.")
        void leavesNoLineForARefusedBooking() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            List<Line> before = lines(history(holders.get("Anna")));
            assertThat(before).containsExactly(new Line(-5050L, 4950L), new Line(10000L, 10000L));

            MvcTestResult refused = book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders);

            assertThat(refused).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(body(refused).path("code").asString()).isEqualTo("INSUFFICIENT_FUNDS");
            assertThat(lines(history(holders.get("Anna")))).containsExactly(new Line(-5050L, 4950L),
                    new Line(10000L, 10000L));
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(5000L, 5000L));
            assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            // Only the first transfer booked its fee.
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        @Test
        @DisplayName("Counter-example: The one where `transfers-service` retries Anna's transfer to John after a timeout, and gets "
                + "the existing entry back (`book-journal-entry.md` Rule 5). Anna still sees one −50.50 EUR line, not two.")
        void showsOneLineForABookingAndItsRetry() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10100);
            long feeBefore = internalBalance(holders.get("FEE"));
            String t1 = UUID.randomUUID().toString();
            assertThat(book(t1, "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult retry = book(t1, "Anna -5050, John +5000, FEE +50", holders);

            assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true");
            assertThat(lines(history(holders.get("Anna")))).containsExactly(new Line(-5050L, 5050L),
                    new Line(10100L, 10100L));
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(5000L, 5000L));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        // The ledger never learns that transfers-service lost its answer: the booking happened, and the answer is dropped.
        @Test
        @DisplayName("Counter-example: The one where Anna's transfer is still PENDING in `transfers-service` after a timeout, but "
                + "the booking happened. Her history shows the −50.50 EUR line: the history shows what the ledger booked, "
                + "whatever the transfer's state.")
        void showsTheLineOfABookingWhoseAnswerWasLost() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            long feeBefore = internalBalance(holders.get("FEE"));
            book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders);

            MvcTestResult history = history(holders.get("Anna"));

            assertThat(history).hasStatus(200);
            assertThat(lines(history)).containsExactly(new Line(-5050L, 4950L), new Line(10000L, 10000L));
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(5000L, 5000L));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

        @Test
        @DisplayName("Counter-example: The one where Anna empties and closes her account. She still sees its whole history, "
                + "ending at a balance of 0.00 EUR, as she still sees the account itself (`close-account.md` Rule 4).")
        void showsTheWholeHistoryOfAClosedAccount() {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 5050);
            long feeBefore = internalBalance(holders.get("FEE"));
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);
            close(holders.get("Anna"));

            MvcTestResult history = history(holders.get("Anna"));

            assertThat(history).hasStatus(200);
            assertThat(lines(history)).containsExactly(new Line(-5050L, 0L), new Line(5050L, 5050L));
            assertThat(lines(history(holders.get("John")))).containsExactly(new Line(5000L, 5000L));
            assertThat(internalBalance(holders.get("FEE")) - feeBefore).isEqualTo(50L);
        }

    }

    @Nested
    @DisplayName("Rule 2: Must show what booked each posting, and never another customer's account")
    class Rule2 {

        // A bank officer funds Anna with 100.00 EUR; in the transfer rows Anna then sends T1 (Anna -50.50, John +50.00,
        // FEE +0.50). The line read is the newest on the account. Its entry and time are the ones the booking answered
        // with; the kind is the booking's own kind, and a first-money line has no caller's id (Q4).
        @ParameterizedTest(name = "{0}, {1}: {2} {3}, {4}, {5}")
        @CsvSource(delimiter = '|', textBlock = """
                # whose history | booking                                        | amount | balance after | kind        | transfer id
                Anna's          | transfer T1 (Anna −50.50, John +50.00, FEE +0.50) | -5050  | 4950          | TRANSFER    | T1
                John's          | the same transfer T1                           | 5000   | 5000          | TRANSFER    | T1
                Anna's          | first money (SETTLEMENT −100.00, Anna +100.00) | 10000  | 10000         | FIRST_MONEY | none
                """)
        void showsWhatBookedEachPosting(String whose, String booking, long amount, long balanceAfter, String kind,
                String transferId) {
            Map<String, Holder> holders = annaJohnAndFee();
            JsonNode booked = fundFromSettlement(holders.get("Anna"), 10000);
            String t1 = UUID.randomUUID().toString();
            if (booking.contains("T1")) {
                MvcTestResult transfer = book(t1, "Anna -5050, John +5000, FEE +50", holders);
                assertThat(transfer).hasStatus(201);
                booked = body(transfer);
            }
            Holder read = whose.equals("John's") ? holders.get("John") : holders.get("Anna");

            MvcTestResult history = history(read);

            assertThat(history).hasStatus(200);
            JsonNode line = body(history).required("items").get(0);
            assertThat(line.required("amountMinor").longValue()).isEqualTo(amount);
            assertThat(line.required("currency").asString()).isEqualTo("EUR");
            assertThat(line.required("balanceAfterMinor").longValue()).isEqualTo(balanceAfter);
            assertThat(line.path("entryId").asString()).isEqualTo(booked.required("id").asString());
            assertThat(line.path("bookedAt").asString()).endsWith("Z");
            assertThat(Instant.parse(line.path("bookedAt").asString()))
                .isEqualTo(Instant.parse(booked.required("bookedAt").asString()));
            assertThat(line.path("kind").asString()).isEqualTo(kind);
            if (transferId.equals("T1")) {
                assertThat(line.path("transferId").asString()).isEqualTo(t1);
            }
            else {
                assertThat(line.has("transferId")).isFalse();
            }
        }

        @Test
        @DisplayName("Counter-example: The one where Anna reads the line of T1. She does not see John's account or the FEE "
                + "account, and John does not see Anna's: the history shows only the posting on the account read, never the "
                + "other postings of the entry.")
        void showsOnlyThePostingOnTheAccountRead() throws Exception {
            Map<String, Holder> holders = annaJohnAndFee();
            fundFromSettlement(holders.get("Anna"), 10000);
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            MvcTestResult annas = history(holders.get("Anna"));
            MvcTestResult johns = history(holders.get("John"));

            assertThat(annas).hasStatus(200);
            assertThat(johns).hasStatus(200);
            String settlement = internalAccountId("SETTLEMENT", "EUR");
            String annasText = annas.getResponse().getContentAsString();
            String johnsText = johns.getResponse().getContentAsString();
            assertThat(annasText).doesNotContain(holders.get("John").accountId(), holders.get("FEE").accountId(), settlement);
            assertThat(johnsText).doesNotContain(holders.get("Anna").accountId(), holders.get("FEE").accountId());
            // One line per posting on the account read: Anna's transfer and her funding, John's transfer.
            assertThat(lines(annas)).containsExactly(new Line(-5050L, 4950L), new Line(10000L, 10000L));
            assertThat(lines(johns)).containsExactly(new Line(5000L, 5000L));
            JsonNode annasLine = body(annas).required("items").get(0);
            assertThat(annasLine.propertyNames()).containsExactlyInAnyOrder("entryId", "bookedAt", "kind", "transferId",
                    "amountMinor", "currency", "balanceAfterMinor");
        }

    }

    @Nested
    @DisplayName("Rule 3: Must show the history only to the account's owner")
    class Rule3 {

        // A bank officer funds Anna's account with 100.00 EUR. For the closed account she first sends all of it to John
        // (Anna -100.00, John +100.00, with no fee, so she can empty it) and closes it. John is another customer.
        @ParameterizedTest(name = "{0}, {1}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks                                                   | account          | outcome
                Anna                                                         | her own, open    | shown
                Anna                                                         | her own, closed  | shown
                Anna, signed in with read-only permission                    | her own          | shown
                John                                                         | Anna's           | account not found
                # the same answer as above
                John                                                         | does not exist   | account not found
                # not signed in, or with an invalid sign-in
                someone not signed in                                        | Anna's           | not signed in
                someone with an expired sign-in                              | Anna's           | not signed in
                someone signed in by an identity provider we do not trust    | Anna's           | not signed in
                Anna, signed in without the permission to read accounts      | her own          | missing permission
                """)
        void showsTheHistoryOnlyToTheAccountsOwner(String whoAsks, String account, String outcome) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            Holder anna = holders.get("Anna");
            fundFromSettlement(anna, 10000);
            if (account.equals("her own, closed")) {
                assertThat(book(UUID.randomUUID().toString(), "Anna -10000, John +10000", holders)).hasStatus(201);
                close(anna);
            }
            String token = switch (whoAsks) {
                case "Anna" -> TestTokens.tokenFor(anna.customerId());
                case "Anna, signed in with read-only permission" -> TestTokens.readOnlyTokenFor(anna.customerId());
                case "John" -> TestTokens.tokenFor(holders.get("John").customerId());
                case "someone not signed in" -> null;
                case "someone with an expired sign-in" -> TestTokens.expiredTokenFor(anna.customerId());
                case "someone signed in by an identity provider we do not trust" ->
                    TestTokens.tokenSignedByAnotherKeyFor(anna.customerId());
                case "Anna, signed in without the permission to read accounts" ->
                    TestTokens.transfersOnlyTokenFor(anna.customerId());
                default -> throw new IllegalArgumentException(whoAsks);
            };
            String accountId = account.equals("does not exist") ? UUID.randomUUID().toString() : anna.accountId();

            MvcTestResult response = historyAs(token, accountId);

            switch (outcome) {
                case "shown" -> {
                    assertThat(response).hasStatus(200);
                    if (account.equals("her own, closed")) {
                        assertThat(lines(response)).containsExactly(new Line(-10000L, 0L), new Line(10000L, 10000L));
                    }
                    else {
                        assertThat(lines(response)).containsExactly(new Line(10000L, 10000L));
                    }
                }
                case "account not found" -> assertProblem(response, 404, "ACCOUNT_NOT_FOUND");
                case "not signed in" -> assertProblem(response, 401, "UNAUTHENTICATED");
                case "missing permission" -> assertProblem(response, 403, "MISSING_PERMISSION");
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        @Test
        @DisplayName("Counter-example: The one where Anna asks for the history of a FEE or SETTLEMENT account. It has no owner, "
                + "so it is \"account not found\", as for any account she does not own.")
        void reportsAnInternalAccountAsNotFound() {
            Map<String, Holder> holders = annaJohnAndFee();
            Holder anna = holders.get("Anna");
            // Both internal accounts have postings that a customer must not see: SETTLEMENT funds Anna, and FEE gets her fee.
            fundFromSettlement(anna, 10000);
            assertThat(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders)).hasStatus(201);

            for (String accountId : List.of(holders.get("FEE").accountId(), internalAccountId("SETTLEMENT", "EUR"))) {
                MvcTestResult response = historyAs(TestTokens.tokenFor(anna.customerId()), accountId);

                assertProblem(response, 404, "ACCOUNT_NOT_FOUND");
            }
        }

        /** A refusal shows no line: the answer is the problem alone. */
        private void assertProblem(MvcTestResult response, int status, String code) {
            assertThat(response).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
            JsonNode problem = body(response);
            assertThat(problem.path("code").asString()).isEqualTo(code);
            assertThat(problem.has("items")).isFalse();
        }

    }

    @Nested
    @DisplayName("Rule 4: Must page through the history without skipping or repeating a posting")
    class Rule4 {

        // Anna's account has 3 postings, P3 the newest: a bank officer funds it with 100.00 EUR (P1), then she sends John
        // 10.00 EUR (P2) and 20.00 EUR (P3). A page with no next page leaves the cursor out, as other answers leave out a
        // field that has no value. An invalid request is VALIDATION_FAILED.
        @ParameterizedTest(name = "{0}: {1}; next page {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # request                                                  | lines                         | next page
                2 per page                                                 | P3, P2                        | a cursor
                2 per page, from that cursor                               | P1                            | none: the end
                # exactly full, and no more postings
                3 per page                                                 | P3, P2, P1                    | none: the end, even though the page is full
                no page size                                               | P3, P2, P1                    | none; the default page size is 50
                100 per page                                               | P3, P2, P1                    | none; 100 is the largest page
                # just outside the page sizes allowed
                0 per page                                                 | refused as an invalid request | -
                101 per page                                               | refused as an invalid request | -
                a cursor that is not one this service gave                 | refused as an invalid request | -
                a cursor that the history of Anna's other account gave     | refused as an invalid request | -
                """)
        void pagesThroughTheHistoryWithoutSkippingOrRepeatingAPosting(String request, String lines, String nextPage) {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            Holder anna = holders.get("Anna");
            fundFromSettlement(anna, 10000);
            assertThat(book(UUID.randomUUID().toString(), "Anna -1000, John +1000", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "Anna -2000, John +2000", holders)).hasStatus(201);
            Map<String, Line> postings = Map.of("P3", new Line(-2000L, 7000L), "P2", new Line(-1000L, 9000L), "P1",
                    new Line(10000L, 10000L));

            MvcTestResult page = switch (request) {
                case "2 per page" -> page(anna, "2", null);
                case "2 per page, from that cursor" -> page(anna, "2", nextCursor(page(anna, "2", null)));
                case "3 per page" -> page(anna, "3", null);
                case "no page size" -> page(anna, null, null);
                case "100 per page" -> page(anna, "100", null);
                case "0 per page" -> page(anna, "0", null);
                case "101 per page" -> page(anna, "101", null);
                case "a cursor that is not one this service gave" -> page(anna, "2", "not-a-cursor");
                case "a cursor that the history of Anna's other account gave" -> {
                    // Anna's second account has two postings, so a page of one gives a cursor.
                    Holder other = openAccount(anna.customerId(), "EUR");
                    fundFromSettlement(other, 1000);
                    fundFromSettlement(other, 2000);
                    yield page(anna, "1", nextCursor(page(other, "1", null)));
                }
                default -> throw new IllegalArgumentException(request);
            };

            if (lines.equals("refused as an invalid request")) {
                assertThat(page).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
                assertThat(body(page).path("code").asString()).isEqualTo("VALIDATION_FAILED");
                assertThat(body(page).has("items")).isFalse();
                return;
            }
            assertThat(lines(page)).containsExactlyElementsOf(
                    List.of(lines.split(", ")).stream().map(postings::get).toList());
            if (nextPage.equals("a cursor")) {
                assertThat(body(page).path("nextCursor").asString()).isNotBlank();
            }
            else {
                assertThat(body(page).has("nextCursor")).isFalse();
            }
        }

        @Test
        @DisplayName("The one where Anna reads the first page (P3, P2), and John then sends her 10.00 EUR, which books P4. Her "
                + "next page, from the cursor, is P1: nothing skipped and nothing repeated. P4 appears when she reads the "
                + "first page again.")
        void continuesFromTheCursorWhileANewPostingArrives() {
            Map<String, Holder> holders = new LinkedHashMap<>();
            holders.put("Anna", openCustomerAccount("EUR"));
            holders.put("John", openCustomerAccount("EUR"));
            Holder anna = holders.get("Anna");
            fundFromSettlement(anna, 10000);
            fundFromSettlement(holders.get("John"), 1000);
            assertThat(book(UUID.randomUUID().toString(), "Anna -1000, John +1000", holders)).hasStatus(201);
            assertThat(book(UUID.randomUUID().toString(), "Anna -2000, John +2000", holders)).hasStatus(201);
            MvcTestResult first = page(anna, "2", null);
            assertThat(lines(first)).containsExactly(new Line(-2000L, 7000L), new Line(-1000L, 9000L));
            String cursor = nextCursor(first);

            // P4: John sends Anna 10.00 EUR.
            assertThat(book(UUID.randomUUID().toString(), "John -1000, Anna +1000", holders)).hasStatus(201);
            MvcTestResult next = page(anna, "2", cursor);

            assertThat(lines(next)).containsExactly(new Line(10000L, 10000L));
            assertThat(body(next).has("nextCursor")).isFalse();
            MvcTestResult firstAgain = page(anna, "2", null);
            assertThat(lines(firstAgain)).containsExactly(new Line(1000L, 8000L), new Line(-2000L, 7000L));
            assertThat(body(firstAgain).path("nextCursor").asString()).isNotBlank();
        }

        @Test
        @DisplayName("Counter-example: The one where Anna's new account has no postings. The first page is empty, with no next "
                + "page.")
        void showsAnEmptyFirstPageForANewAccount() {
            Holder anna = openCustomerAccount("EUR");

            MvcTestResult page = page(anna, null, null);

            assertThat(lines(page)).isEmpty();
            assertThat(body(page).has("nextCursor")).isFalse();
        }

        /** One page of the owner's history; a null page size or cursor is left out of the request. */
        private MvcTestResult page(Holder holder, String limit, String cursor) {
            var request = mvc.get().uri("/api/v1/accounts/{id}/postings", holder.accountId())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()));
            if (limit != null) {
                request.param("limit", limit);
            }
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            return request.exchange();
        }

        /** The cursor a page gives for the next one; the page must have one. */
        private String nextCursor(MvcTestResult page) {
            assertThat(page).hasStatus(200);
            String cursor = body(page).path("nextCursor").asString();
            assertThat(cursor).isNotBlank();
            return cursor;
        }

    }

    /** One line of a history: the posting's signed amount and the balance after it, in minor units. */
    private record Line(long amountMinor, long balanceAfterMinor) {
    }

    /** An account the test books to. A customer's has its owner; an internal one (FEE, SETTLEMENT) has none. */
    private record Holder(String customerId, String accountId) {
    }

    /** Reads {@code "-5050 4950, +10000 10000"}; {@code none} is a history without lines. */
    private static List<Line> expectedLines(String table) {
        if (table.equals("none")) {
            return List.of();
        }
        List<Line> lines = new ArrayList<>();
        for (String line : table.split(", ")) {
            String[] parts = line.trim().split(" ");
            lines.add(new Line(Long.parseLong(parts[0]), Long.parseLong(parts[1])));
        }
        return lines;
    }

    /** Every line of the first page, in the order shown. Every posting in these tests is in EUR. */
    private List<Line> lines(MvcTestResult history) {
        assertThat(history).hasStatus(200);
        List<Line> lines = new ArrayList<>();
        for (JsonNode item : body(history).required("items")) {
            assertThat(item.required("currency").asString()).isEqualTo("EUR");
            lines.add(new Line(item.required("amountMinor").longValue(), item.required("balanceAfterMinor").longValue()));
        }
        return lines;
    }

    /** The owner reads the history of their own account. */
    private MvcTestResult history(Holder holder) {
        return historyAs(TestTokens.tokenFor(holder.customerId()), holder.accountId());
    }

    /** Reads an account's history with {@code token}; a null token sends no sign-in at all. */
    private MvcTestResult historyAs(String token, String accountId) {
        var request = mvc.get().uri("/api/v1/accounts/{id}/postings", accountId);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return request.exchange();
    }

    private Map<String, Holder> annaJohnAndFee() {
        Map<String, Holder> holders = new LinkedHashMap<>();
        holders.put("Anna", openCustomerAccount("EUR"));
        holders.put("John", openCustomerAccount("EUR"));
        holders.put("FEE", new Holder(null, internalAccountId("FEE", "EUR")));
        return holders;
    }

    /** A new customer opens an account through the public API (`open-account.md`). */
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

    /** The customer closes their own empty account through the public API (`close-account.md`). */
    private void close(Holder holder) {
        MvcTestResult closed = mvc.post().uri("/api/v1/accounts/{id}/close", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .exchange();
        assertThat(closed).hasStatus(200);
    }

    /** The first money: a bank officer books it from SETTLEMENT (`book-journal-entry.md` Rule 7). Returns the entry booked. */
    private JsonNode fundFromSettlement(Holder holder, long amountMinor) {
        String settlement = internalAccountId("SETTLEMENT", "EUR");
        MvcTestResult funded = mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.officerTokenFor(UUID.randomUUID().toString()))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "FIRST_MONEY", "postings", List.of(
                        Map.of("accountId", settlement, "amountMinor", -amountMinor, "currency", "EUR"),
                        Map.of("accountId", holder.accountId(), "amountMinor", amountMinor, "currency", "EUR")))))
                .exchange();
        assertThat(funded).hasStatus(201);
        return body(funded);
    }

    /**
     * Books a transfer as {@code transfers-service}, with {@code transferId} as its own id for the booking. Reads
     * {@code "Anna -5050, John +5000, FEE +50"}: holder and signed amount in minor units, all in EUR.
     */
    private MvcTestResult book(String transferId, String postings, Map<String, Holder> holders) {
        List<Map<String, Object>> body = new ArrayList<>();
        for (String posting : postings.split(", ")) {
            String[] parts = posting.trim().split(" ");
            body.add(Map.of("accountId", holders.get(parts[0]).accountId(), "amountMinor", Long.parseLong(parts[1]),
                    "currency", "EUR"));
        }
        return mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .header(IDEMPOTENCY_KEY, transferId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("kind", "TRANSFER", "postings", body)))
                .exchange();
    }

    /** Internal accounts are created by a migration (`book-journal-entry.md` Q5); a caller finds them by kind and currency. */
    private String internalAccountId(String kind, String currency) {
        MvcTestResult response = mvc.get().uri("/internal/accounts?kind={kind}&currency={currency}", kind, currency)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .exchange();
        assertThat(response).hasStatus(200);
        JsonNode items = body(response).required("items");
        assertThat(items).isNotEmpty();
        return items.get(0).required("id").asString();
    }

    /** The owner reads their own account (`open-account.md` Rule 4). */
    private long balance(Holder holder) {
        MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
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
