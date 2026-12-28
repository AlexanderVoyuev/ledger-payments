package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.sql.DataSource;

import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestTokens;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Acceptance tests for Rules 1 to 3 of {@code docs/specs/ledger-under-load.md}; Rule 4 is {@code LedgerPropertyTest}. They
 * are the concurrency proofs of {@code test-rules.md}: never scale them down.
 * <p>
 * Without {@code TestClock} their context differs from that of the other acceptance tests, so they have a database of their
 * own: their thousands of waiting outbox events would delay the tests that read Kafka.
 * <p>
 * 200 callers share 10 database connections, so on a busy machine one may wait longer than the 5 seconds of the other
 * tests. Here it may wait 30 seconds, HikariCP's default, as in the deployed service.
 */
@SpringBootTest(properties = "spring.datasource.hikari.connection-timeout=30000")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class })
@ExtendWith(LedgerInvariants.class)
class LedgerUnderLoadIT {

    private static final int WORKERS = 200;

    private static final int CUSTOMERS = 10;

    private static final int TRANSFERS = 10_000;

    /** Many times what the load needs. A booking that is still waiting then waits for ever, as far as a test can tell. */
    private static final Duration NOTHING_WAITS_LONGER_THAN = Duration.ofMinutes(3);

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Marks an answer as the repeat of an earlier one (web-rules.md). */
    private static final String REPLAYED = "Idempotent-Replayed";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final DataSource dataSource;

    LedgerUnderLoadIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired DataSource dataSource) {
        this.mvc = mvc;
        this.json = json;
        this.dataSource = dataSource;
    }

    @Nested
    @DisplayName("Rule 1: Must book every transfer that can be paid for, however many arrive at once")
    class Rule1 {

        // With 1,500.00 EUR each can pay for all their transfers before anything comes in, so whatever the order, none may be
        // refused. The counter-example is in here too: opposite transfers between two customers meet all the time.
        @Test
        @DisplayName("The one where each customer holds 1,500.00 EUR, enough for all 1,000 transfers they send, and 200 callers send "
                + "the 10,000 transfers. All are booked, none is refused, and none waits for ever. Each customer ends at 1,000.00 "
                + "EUR, and each fee sub-account has 625.00 EUR more.")
        void booksEveryTransferWithExactBalances() throws Exception {
            List<Customer> customers = customersHolding(150_000);
            List<String> fees = internalAccountIds("FEE");
            assertThat(fees).hasSize(8);
            List<Long> feesBefore = internalBalances(fees);

            List<Answer> answers = atOnce(WORKERS, TRANSFERS,
                    i -> List.of(sendOneEuro(i, UUID.randomUUID().toString(), customers, fees)));

            assertThat(countByOutcome(answers)).isEqualTo(Map.of("201", 10_000L));
            assertThat(answers.stream().map(Answer::entryId).distinct()).hasSize(10_000);
            assertThat(balances(customers)).isEqualTo(Collections.nCopies(10, 100_000L));
            assertThat(changes(feesBefore, internalBalances(fees))).isEqualTo(Collections.nCopies(8, 62_500L));
        }

    }

    @Nested
    @DisplayName("Rule 2: Must never take an account below zero, however many bookings want the same money")
    class Rule2 {

        // At most 2,500 transfers are reversed, so at most 4,500 can be booked at all: more than half must be refused.
        @Test
        @DisplayName("The one where each customer holds 100.00 EUR, and 200 callers send the same 10,000 transfers. One in four is "
                + "reversed at once if it was booked: sender +1.50, receiver −1.00, FEE −0.50. The customers hold 1,000.00 EUR "
                + "together and every transfer costs them 0.50 EUR, which only a reversal gives back, so at most 2,000 transfers "
                + "stay booked and not reversed. A transfer or a reversal without the money is refused as \"insufficient funds\". "
                + "No account is below zero after any booking, and the customers' balances and the new fees together are still "
                + "1,000.00 EUR.")
        void neverTakesAnAccountBelowZeroWhenMoneyRunsOut() throws Exception {
            List<Customer> customers = customersHolding(10_000);
            List<String> fees = internalAccountIds("FEE");
            List<Long> feesBefore = internalBalances(fees);

            List<Answer> answers = atOnce(WORKERS, TRANSFERS, i -> sendAndReverseOneInFour(i, customers, fees));

            Map<String, Long> outcomes = countByOutcome(answers);
            // A reversal is refused only if the receiver spent the money first, which no run can promise.
            assertThat(outcomes).containsKeys("201", "422 INSUFFICIENT_FUNDS", "reversal 201");
            assertThat(outcomes.keySet())
                .isSubsetOf("201", "422 INSUFFICIENT_FUNDS", "reversal 201", "reversal 422 INSUFFICIENT_FUNDS");
            long stayBooked = outcomes.get("201") - outcomes.get("reversal 201");
            assertThat(stayBooked).isBetween(1L, 2_000L);
            assertThat(answers.stream().flatMap(answer -> answer.postings().stream()))
                .allSatisfy(posting -> assertThat(posting.balanceAfterMinor()).isNotNegative());
            assertHoldWhatTheCallersWereTold(customers, 10_000, answers);
            long feesTaken = sum(changes(feesBefore, internalBalances(fees)));
            assertThat(feesTaken).isEqualTo(50 * stayBooked);
            assertThat(sum(balances(customers)) + feesTaken).isEqualTo(100_000L);
        }

        /**
         * One in four, but another one in every 40 transfers, so that every sender and every fee sub-account has its share:
         * they repeat every 10 and every 8 transfers.
         */
        private List<Answer> sendAndReverseOneInFour(int i, List<Customer> customers, List<String> fees) {
            String transferId = UUID.randomUUID().toString();
            Answer transfer = sendOneEuro(i, transferId, customers, fees);
            boolean chosen = i % 4 == (i / 40) % 4;
            return chosen && transfer.outcome().equals("201") ? List.of(transfer, reverse(transferId)) : List.of(transfer);
        }

        /** No booking is lost, and no refused one moved money. */
        private void assertHoldWhatTheCallersWereTold(List<Customer> customers, long before, List<Answer> answers) {
            Map<String, Long> told = answers.stream()
                .flatMap(answer -> answer.postings().stream())
                .collect(Collectors.groupingBy(Posted::accountId, Collectors.summingLong(Posted::amountMinor)));
            assertThat(balances(customers))
                .isEqualTo(customers.stream().map(customer -> before + told.getOrDefault(customer.accountId(), 0L)).toList());
        }

        // John's booking is held up between its start and its end: it locks its accounts in the order of their ids, and John's
        // comes before Anna's, so it waits for John's while Anna's stays free for her own transfer.
        @Test
        @DisplayName("Counter-example: The one where Anna holds 1.00 EUR, and John's transfer of 1.00 EUR to her has started but is "
                + "not booked yet. Her own transfer of 1.00 EUR, which costs 1.50 EUR, is refused as \"insufficient funds\" and "
                + "moves nothing: only money that is already booked counts.")
        void doesNotCountMoneyThatIsOnItsWay() throws Exception {
            List<Customer> byId = Stream.of(openAccount(), openAccount())
                .sorted(Comparator.comparing(Customer::accountId))
                .toList();
            Customer john = byId.get(0);
            Customer anna = byId.get(1);
            Customer maria = openAccount();
            fund(john, 150);
            fund(anna, 100);
            List<String> fees = internalAccountIds("FEE");

            ExecutorService caller = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
            try (Connection lock = dataSource.getConnection()) {
                lock.setAutoCommit(false);
                int lockHolder = lockAccount(lock, john);
                Future<Answer> onItsWay = caller.submit(() -> book(UUID.randomUUID().toString(), john.accountId(), -150,
                        anna.accountId(), 100, fees.get(0)));
                awaitSessionWaitingFor(lockHolder);

                Answer refused = book(UUID.randomUUID().toString(), anna.accountId(), -150, maria.accountId(), 100, fees.get(1));

                assertThat(refused.outcome()).isEqualTo("422 INSUFFICIENT_FUNDS");
                assertThat(balances(List.of(john, anna, maria))).containsExactly(150L, 100L, 0L);
                lock.rollback();
                assertThat(onItsWay.get(30, SECONDS).outcome()).isEqualTo("201");
            }
            finally {
                caller.shutdownNow();
            }
            assertThat(balances(List.of(john, anna, maria))).containsExactly(0L, 200L, 0L);
        }

        /** Locks the account's row as a booking does, and returns the id of the session that holds it. */
        private static int lockAccount(Connection connection, Customer customer) throws SQLException {
            try (PreparedStatement select = connection
                .prepareStatement("SELECT pg_backend_pid() FROM account WHERE id = ?::uuid FOR UPDATE")) {
                select.setString(1, customer.accountId());
                try (ResultSet row = select.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    return row.getInt(1);
                }
            }
        }

        private void awaitSessionWaitingFor(int lockHolder) {
            JdbcClient jdbc = JdbcClient.create(dataSource);
            await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc
                    .sql("SELECT count(*) FROM pg_stat_activity WHERE :lockHolder = ANY(pg_blocking_pids(pid))")
                    .param("lockHolder", lockHolder)
                    .query(Integer.class)
                    .single() == 1);
        }

    }

    @Nested
    @DisplayName("Rule 3: Must book identical requests once, however many arrive at once")
    class Rule3 {

        // Anna can pay 20 times, so a second booking would go through rather than be refused for lack of funds.
        @Test
        @DisplayName("The one where Anna holds 1,010.00 EUR, enough to pay 20 times, and the same request for T1 arrives 20 times at "
                + "once. One entry is booked: Anna −50.50, John +50.00, FEE +0.50. All 20 get that entry, 19 of them marked as a "
                + "repeat. Anna ends at 959.50 EUR.")
        void booksTwentyIdenticalRequestsOnce() throws Exception {
            Customer anna = customerHolding(101_000);
            Customer john = openAccount();
            String fee = internalAccountIds("FEE").getFirst();
            long feeBefore = internalBalance(fee);
            String t1 = UUID.randomUUID().toString();

            List<Answer> answers = atOnce(20, 20,
                    i -> List.of(book(t1, anna.accountId(), -5050, john.accountId(), 5000, fee)));

            assertThat(countByOutcome(answers)).isEqualTo(Map.of("201", 20L));
            assertThat(answers.stream().map(Answer::entryId).distinct()).hasSize(1);
            assertThat(answers.stream().filter(Answer::replayed)).hasSize(19);
            assertThat(answers.stream().map(Answer::postings).distinct()).containsExactly(
                    List.of(new Posted(anna.accountId(), -5050, 95_950), new Posted(john.accountId(), 5000, 5000),
                            new Posted(fee, 50, feeBefore + 50)));
            assertThat(balances(List.of(anna, john))).containsExactly(95_950L, 5000L);
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(50L);
        }

        @Test
        @DisplayName("Counter-example: The one where two transfers have the same accounts and amounts but different ids. They are two "
                + "transfers, and both are booked, as in Rule 1.")
        void booksTwoTransfersThatDifferOnlyInTheirIds() throws Exception {
            Customer anna = customerHolding(10_100);
            Customer john = openAccount();
            String fee = internalAccountIds("FEE").getFirst();
            long feeBefore = internalBalance(fee);

            List<Answer> answers = atOnce(2, 2, i -> List
                .of(book(UUID.randomUUID().toString(), anna.accountId(), -5050, john.accountId(), 5000, fee)));

            assertThat(countByOutcome(answers)).isEqualTo(Map.of("201", 2L));
            assertThat(answers.stream().map(Answer::entryId).distinct()).hasSize(2);
            assertThat(answers.stream().filter(Answer::replayed)).isEmpty();
            assertThat(balances(List.of(anna, john))).containsExactly(0L, 10_000L);
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(100L);
        }

    }

    /**
     * The {@code i}-th transfer of 1.00 EUR. Over 10,000 of them every customer sends to, and receives from, each of the
     * other nine.
     */
    private Answer sendOneEuro(int i, String transferId, List<Customer> customers, List<String> fees) {
        int from = i % CUSTOMERS;
        int to = (from + 1 + (i / CUSTOMERS) % (CUSTOMERS - 1)) % CUSTOMERS;
        return book(transferId, customers.get(from).accountId(), -150, customers.get(to).accountId(), 100,
                fees.get(i % fees.size()));
    }

    /**
     * Sends {@code requests} requests from {@code workers} threads that all start together, and returns every answer. It ends
     * in any case: a worker still waiting at the time limit is given up, and after a call that failed without an answer no new
     * one starts. PostgreSQL takes a second to end each deadlock, so a ledger that deadlocks would otherwise fail very slowly.
     */
    private static List<Answer> atOnce(int workers, int requests, IntFunction<List<Answer>> request) throws Exception {
        AtomicInteger next = new AtomicInteger();
        CountDownLatch allReady = new CountDownLatch(workers);
        Callable<List<Answer>> worker = () -> {
            List<Answer> own = new ArrayList<>();
            allReady.countDown();
            allReady.await();
            for (int i = next.getAndIncrement(); i < requests; i = next.getAndIncrement()) {
                List<Answer> given = request.apply(i);
                own.addAll(given);
                if (given.stream().anyMatch(Answer::failed)) {
                    next.set(requests);
                }
            }
            return own;
        };
        // Daemon threads, and never close(), which waits without a limit for a worker that is stuck.
        ExecutorService callers = Executors.newFixedThreadPool(workers, Thread.ofPlatform().daemon().factory());
        try {
            List<Future<List<Answer>>> sent = callers.invokeAll(Collections.nCopies(workers, worker),
                    NOTHING_WAITS_LONGER_THAN.toSeconds(), SECONDS);
            assertThat(sent.stream().filter(Future::isCancelled)).as("Workers still waiting after %s", NOTHING_WAITS_LONGER_THAN)
                .isEmpty();
            List<Answer> answers = new ArrayList<>();
            for (Future<List<Answer>> own : sent) {
                answers.addAll(own.get());
            }
            return answers;
        }
        finally {
            callers.shutdownNow();
        }
    }

    private static Map<String, Long> countByOutcome(List<Answer> answers) {
        return answers.stream().collect(Collectors.groupingBy(Answer::outcome, Collectors.counting()));
    }

    /** A customer and their one EUR account. */
    private record Customer(String customerId, String accountId) {
    }

    /** One posting of an answer. */
    private record Posted(String accountId, long amountMinor, long balanceAfterMinor) {
    }

    /** What a caller was told: the status, with the problem's code if there is one, and the entry if it was booked. */
    private record Answer(String outcome, String entryId, boolean replayed, List<Posted> postings) {

        /** The service gave no answer at all. */
        boolean failed() {
            return outcome.contains("failed");
        }

    }

    /** Books as {@code transfers-service}: the sender pays the amount and a fee of 0.50 EUR. */
    private Answer book(String transferId, String from, long debitMinor, String to, long creditMinor, String fee) {
        MvcTestResult response = send(TestTokens.serviceTokenFor("transfers-service"), transferId, "TRANSFER",
                List.of(posting(from, debitMinor), posting(to, creditMinor), posting(fee, 50)));
        return answer(response, "");
    }

    /** Asks for the reversal as {@code transfers-service}; its outcome is marked as a reversal's. */
    private Answer reverse(String transferId) {
        return answer(mvc.post().uri("/internal/reversals")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor("transfers-service"))
            .header(IDEMPOTENCY_KEY, transferId)
            .exchange(), "reversal ");
    }

    private Answer answer(MvcTestResult response, String kind) {
        // A deadlock, for example, which the service does not turn into an answer.
        if (response.getUnresolvedException() != null) {
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(response.getUnresolvedException());
            return new Answer(kind + "failed: " + cause, null, false, List.of());
        }
        int status = response.getResponse().getStatus();
        JsonNode body = body(response);
        if (status != 201) {
            return new Answer(kind + status + " " + body.path("code").asString(), null, false, List.of());
        }
        List<Posted> postings = new ArrayList<>();
        for (JsonNode posting : body.required("postings")) {
            postings.add(new Posted(posting.required("accountId").asString(), posting.required("amountMinor").longValue(),
                    posting.required("balanceAfterMinor").longValue()));
        }
        boolean replayed = response.getResponse().getHeader(REPLAYED) != null;
        return new Answer(kind + "201", body.required("id").asString(), replayed, postings);
    }

    private static Map<String, Object> posting(String accountId, long amountMinor) {
        return Map.of("accountId", accountId, "amountMinor", amountMinor, "currency", "EUR");
    }

    private MvcTestResult send(String token, String sourceId, String kind, List<Map<String, Object>> postings) {
        return mvc.post().uri("/internal/bookings")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header(IDEMPOTENCY_KEY, sourceId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("kind", kind, "postings", postings)))
            .exchange();
    }

    private List<Customer> customersHolding(long amountMinor) {
        List<Customer> customers = new ArrayList<>();
        for (int i = 0; i < CUSTOMERS; i++) {
            customers.add(customerHolding(amountMinor));
        }
        return customers;
    }

    private Customer customerHolding(long amountMinor) {
        Customer customer = openAccount();
        fund(customer, amountMinor);
        return customer;
    }

    /** A bank officer puts the first money into the account ({@code book-journal-entry.md} Rule 7). */
    private void fund(Customer customer, long amountMinor) {
        MvcTestResult funded = send(TestTokens.officerTokenFor(UUID.randomUUID().toString()), UUID.randomUUID().toString(),
                "FIRST_MONEY", List.of(posting(internalAccountIds("SETTLEMENT").getFirst(), -amountMinor),
                        posting(customer.accountId(), amountMinor)));
        assertThat(funded).hasStatus(201);
    }

    private Customer openAccount() {
        String customerId = UUID.randomUUID().toString();
        MvcTestResult opened = mvc.post().uri("/api/v1/accounts")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
            .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                    {"currency": "EUR"}""")
            .exchange();
        assertThat(opened).hasStatus(201);
        return new Customer(customerId, body(opened).required("id").asString());
    }

    private List<String> internalAccountIds(String kind) {
        JsonNode items = read("/internal/accounts?currency=EUR&kind={kind}", kind,
                TestTokens.serviceTokenFor("transfers-service"))
            .required("items");
        List<String> ids = new ArrayList<>();
        items.forEach(item -> ids.add(item.required("id").asString()));
        return ids;
    }

    private List<Long> balances(List<Customer> customers) {
        return customers.stream().map(this::balance).toList();
    }

    private long balance(Customer customer) {
        return read("/api/v1/accounts/{id}", customer.accountId(), TestTokens.tokenFor(customer.customerId()))
            .required("ledgerBalanceMinor")
            .longValue();
    }

    private List<Long> internalBalances(List<String> accountIds) {
        return accountIds.stream().map(this::internalBalance).toList();
    }

    private long internalBalance(String accountId) {
        return read("/internal/accounts/{id}", accountId, TestTokens.serviceTokenFor("transfers-service"))
            .required("ledgerBalanceMinor")
            .longValue();
    }

    private static List<Long> changes(List<Long> before, List<Long> after) {
        List<Long> changes = new ArrayList<>();
        for (int i = 0; i < before.size(); i++) {
            changes.add(after.get(i) - before.get(i));
        }
        return changes;
    }

    private static long sum(List<Long> amounts) {
        return amounts.stream().mapToLong(Long::longValue).sum();
    }

    private JsonNode read(String path, String variable, String token) {
        MvcTestResult response = mvc.get().uri(path, variable)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .exchange();
        assertThat(response).hasStatus(200);
        return body(response);
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

}
