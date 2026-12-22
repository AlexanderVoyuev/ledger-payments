package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
 * Acceptance tests for {@code docs/specs/close-account.md}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class CloseAccountIT {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Marks the first response, sent again to a retry with the same key. */
    private static final String REPLAYED = "Idempotent-Replayed";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final MovableClock clock;

    CloseAccountIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired MovableClock clock) {
        this.mvc = mvc;
        this.json = json;
        this.clock = clock;
    }

    @Nested
    @DisplayName("Rule 1: Must close only an account with a zero balance")
    class Rule1 {

        // The 0.01 EUR row and the same-moment example wait for the booking story (see the spec): until bookings exist,
        // no account can hold money.
        @ParameterizedTest(name = "holds {0} minor units: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # Anna's EUR account holds, in minor units | outcome
                0                                          | closed
                """)
        void closesOnlyAnAccountWithAZeroBalance(long balanceMinor, String outcome) {
            String anna = UUID.randomUUID().toString();
            MvcTestResult opened = openAccount(anna, "EUR");
            assertThat(opened).hasStatus(201);
            String accountId = body(opened).required("id").asString();
            assertThat(getAccount(anna, accountId).required("ledgerBalanceMinor").longValue()).isEqualTo(balanceMinor);

            MvcTestResult response = closeAccount(anna, accountId);

            switch (outcome) {
                case "closed" -> {
                    assertThat(response).hasStatus(200);
                    assertThat(body(response).required("id").asString()).isEqualTo(accountId);
                    assertThat(body(response).required("status").asString()).isEqualTo("CLOSED");
                    JsonNode account = getAccount(anna, accountId);
                    assertThat(account.required("status").asString()).isEqualTo("CLOSED");
                    assertThat(account.required("currency").asString()).isEqualTo("EUR");
                    assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
                    assertThat(account.required("availableBalanceMinor").longValue()).isEqualTo(0L);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

    }

    @Nested
    @DisplayName("Rule 2: Must let only its owner close an account")
    class Rule2 {

        // Anna's account has had no bookings, so it holds 0.00 EUR and closes if the request is allowed.
        @ParameterizedTest(name = "{0} asks to close {1}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks                     | account        | outcome
                Anna                           | her own        | closed
                John                           | Anna's         | account not found
                # the same answer as above
                John                           | does not exist | account not found
                # someone not signed in, or with an invalid token
                someone not signed in          | Anna's         | not signed in
                someone with an invalid token  | Anna's         | not signed in
                Anna, read-only                | her own        | missing permission
                """)
        void letsOnlyItsOwnerCloseAnAccount(String whoAsks, String account, String outcome) {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            MvcTestResult opened = openAccount(anna, "EUR");
            assertThat(opened).hasStatus(201);
            String annasAccount = body(opened).required("id").asString();
            String token = switch (whoAsks) {
                case "Anna" -> TestTokens.tokenFor(anna);
                case "John" -> TestTokens.tokenFor(john);
                case "someone not signed in" -> null;
                case "someone with an invalid token" -> TestTokens.tokenSignedByAnotherKeyFor(anna);
                case "Anna, read-only" -> TestTokens.readOnlyTokenFor(anna);
                default -> throw new IllegalArgumentException(whoAsks);
            };
            String accountId = switch (account) {
                case "her own", "Anna's" -> annasAccount;
                case "does not exist" -> UUID.randomUUID().toString();
                default -> throw new IllegalArgumentException(account);
            };

            MvcTestResult response = closeAccountWith(token, accountId);

            switch (outcome) {
                case "closed" -> {
                    assertThat(response).hasStatus(200);
                    assertThat(body(response).required("id").asString()).isEqualTo(annasAccount);
                    assertThat(body(response).required("status").asString()).isEqualTo("CLOSED");
                    assertThat(getAccount(anna, annasAccount).required("status").asString()).isEqualTo("CLOSED");
                }
                case "account not found" -> {
                    assertThat(response).hasStatus(404);
                    JsonNode problem = body(response);
                    assertThat(problem.path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");
                    // Only the id the caller sent may differ, so an existing account cannot be told from a missing one.
                    assertThat(problem.path("detail").asString()).isEqualTo("Account " + accountId + " was not found");
                    assertThat(problem.has("currency")).isFalse();
                    assertThat(problem.has("ledgerBalanceMinor")).isFalse();
                    assertThat(problem.has("availableBalanceMinor")).isFalse();
                    assertAnnasAccountStaysOpen(anna, annasAccount);
                }
                case "not signed in" -> {
                    assertThat(response).hasStatus(401);
                    assertThat(body(response).path("code").asString()).isEqualTo("UNAUTHENTICATED");
                    assertAnnasAccountStaysOpen(anna, annasAccount);
                }
                case "missing permission" -> {
                    assertThat(response).hasStatus(403);
                    assertThat(body(response).path("code").asString()).isEqualTo("MISSING_PERMISSION");
                    assertAnnasAccountStaysOpen(anna, annasAccount);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        private void assertAnnasAccountStaysOpen(String anna, String annasAccount) {
            JsonNode account = getAccount(anna, annasAccount);
            assertThat(account.required("status").asString()).isEqualTo("OPEN");
            assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
            assertThat(account.required("availableBalanceMinor").longValue()).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 4: Must still show a closed account to its owner")
    class Rule4 {

        @Test
        @DisplayName("The one where Anna reads her closed EUR account. She sees it closed, when it was closed, a balance of 0.00 EUR, "
                + "and that it is not her default.")
        void showsAClosedAccountToItsOwner() {
            String anna = UUID.randomUUID().toString();
            MvcTestResult opened = openAccount(anna, "EUR");
            assertThat(opened).hasStatus(201);
            String accountId = body(opened).required("id").asString();
            // Her first EUR account, so it was her default until it closed.
            assertThat(body(opened).required("isDefault").booleanValue()).isTrue();
            // The database keeps microseconds.
            Instant beforeClosing = clock.instant().truncatedTo(ChronoUnit.MICROS);
            assertThat(closeAccount(anna, accountId)).hasStatus(200);
            Instant afterClosing = clock.instant();

            JsonNode account = getAccount(anna, accountId);

            assertThat(account.required("id").asString()).isEqualTo(accountId);
            assertThat(account.required("currency").asString()).isEqualTo("EUR");
            assertThat(account.required("status").asString()).isEqualTo("CLOSED");
            String closedAt = account.required("closedAt").asString();
            assertThat(closedAt).endsWith("Z");
            assertThat(Instant.parse(closedAt)).isBetween(beforeClosing, afterClosing);
            assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
            assertThat(account.required("availableBalanceMinor").longValue()).isEqualTo(0L);
            assertThat(account.required("isDefault").booleanValue()).isFalse();
        }

        @Test
        @DisplayName("The one where John reads Anna's closed account. He gets \"account not found\", as for an open one.")
        void hidesAClosedAccountFromAnotherCustomer() {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            MvcTestResult opened = openAccount(anna, "EUR");
            assertThat(opened).hasStatus(201);
            String annasAccount = body(opened).required("id").asString();
            assertThat(closeAccount(anna, annasAccount)).hasStatus(200);

            MvcTestResult response = requestAccount(john, annasAccount);

            assertThat(response).hasStatus(404);
            JsonNode problem = body(response);
            assertThat(problem.path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");
            assertThat(problem.path("detail").asString()).isEqualTo("Account " + annasAccount + " was not found");
            assertThat(problem.has("currency")).isFalse();
            assertThat(problem.has("ledgerBalanceMinor")).isFalse();
            assertThat(problem.has("availableBalanceMinor")).isFalse();
            assertThat(problem.has("closedAt")).isFalse();
        }

    }

    @Nested
    @DisplayName("Rule 5: Must close an account at most once per request key and customer")
    class Rule5 {

        // Before every row, Anna first sent key K1 to close account A1, and A1 was closed. She also has A2, and John has
        // J1, both open. Keys are fresh for every row, because nothing rolls back.
        @ParameterizedTest(name = "{0}, {1}, {2}, {3} later: {4}")
        @CsvSource(delimiter = '|', textBlock = """
                # customer | key       | account | later   | outcome
                # a retry, for example after a lost response
                Anna       | K1        | A1      | PT0S    | first response again
                Anna       | K2        | A1      | PT0S    | refused: account closed
                Anna       | K1        | A2      | PT0S    | refused: key already used
                # keys are separate per customer
                John       | K1        | J1      | PT0S    | closed
                Anna       | none      | A2      | PT0S    | refused: no key
                # a blank key: empty or only spaces
                Anna       | empty     | A2      | PT0S    | refused: no key
                Anna       | spaces    | A2      | PT0S    | refused: no key
                # key length and the 24 hours work as in open-account.md Rule 5: the longest key allowed, and one more
                Anna       | 255 chars | A2      | PT0S    | closed
                Anna       | 256 chars | A2      | PT0S    | refused: no key
                # just more than 24 hours later K1 is no longer remembered, so this is not a retry, and A1 is closed
                Anna       | K1        | A1      | PT24H1S | refused: account closed
                """)
        void closesAnAccountAtMostOncePerKeyAndCustomer(String customer, String key, String account, Duration later,
                String outcome) {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            String a1 = openAccountId(anna, "EUR");
            String a2 = openAccountId(anna, "EUR");
            String j1 = openAccountId(john, "EUR");
            String k1 = UUID.randomUUID().toString();
            MvcTestResult first = closeAccount(anna, k1, a1);
            assertThat(first).hasStatus(200).doesNotContainHeader(REPLAYED);
            String sender = switch (customer) {
                case "Anna" -> anna;
                case "John" -> john;
                default -> throw new IllegalArgumentException(customer);
            };
            String sentKey = switch (key) {
                case "K1" -> k1;
                case "K2" -> UUID.randomUUID().toString();
                case "none" -> null;
                case "empty" -> "";
                case "spaces" -> "   ";
                case "255 chars" -> keyOfLength(255);
                case "256 chars" -> keyOfLength(256);
                default -> throw new IllegalArgumentException(key);
            };
            String accountId = switch (account) {
                case "A1" -> a1;
                case "A2" -> a2;
                case "J1" -> j1;
                default -> throw new IllegalArgumentException(account);
            };
            clock.moveForward(later);

            MvcTestResult next = closeAccount(sender, sentKey, accountId);

            switch (outcome) {
                case "first response again" -> {
                    assertThat(next).hasStatus(200).hasHeader(REPLAYED, "true");
                    assertThat(body(next)).isEqualTo(body(first));
                }
                case "refused: account closed" -> {
                    assertThat(next).hasStatus(422).doesNotContainHeader(REPLAYED);
                    assertThat(body(next).path("code").asString()).isEqualTo("ACCOUNT_CLOSED");
                    // Closed once: A1 still shows the first closing.
                    assertThat(getAccount(anna, a1)).isEqualTo(body(first));
                }
                case "refused: key already used" -> {
                    assertThat(next).hasStatus(422).doesNotContainHeader(REPLAYED);
                    assertThat(body(next).path("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                    assertStaysOpen(sender, accountId);
                }
                case "closed" -> {
                    assertThat(next).hasStatus(200).doesNotContainHeader(REPLAYED);
                    assertThat(body(next).required("id").asString()).isEqualTo(accountId);
                    assertThat(getAccount(sender, accountId).required("status").asString()).isEqualTo("CLOSED");
                }
                case "refused: no key" -> {
                    assertThat(next).hasStatus(400).doesNotContainHeader(REPLAYED);
                    assertThat(body(next).path("code").asString()).isEqualTo("VALIDATION_FAILED");
                    assertStaysOpen(sender, accountId);
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        @Test
        @DisplayName("The one where Anna's first request and its retry arrive at the same moment. A1 is closed once, and both get the "
                + "same answer.")
        void closesOnceForARequestAndItsRetryAtTheSameMoment() throws Exception {
            String anna = UUID.randomUUID().toString();
            String a1 = openAccountId(anna, "EUR");
            String k1 = UUID.randomUUID().toString();

            List<MvcTestResult> answers = atTheSameMoment(() -> closeAccount(anna, k1, a1),
                    () -> closeAccount(anna, k1, a1));

            assertThat(answers.get(0)).hasStatus(200);
            assertThat(answers.get(1)).hasStatus(200);
            assertThat(body(answers.get(1))).isEqualTo(body(answers.get(0)));
            // Closed once: the account shows the closing both answers show.
            assertThat(getAccount(anna, a1)).isEqualTo(body(answers.get(0)));
        }

        @Test
        @DisplayName("The one where Anna sends K1 and K2 for A1 at the same moment, for example from two devices. One closes A1; the "
                + "other is refused as \"account closed\", not answered as a repeat.")
        void refusesTheSecondOfTwoKeysForOneAccountAtTheSameMoment() throws Exception {
            String anna = UUID.randomUUID().toString();
            String a1 = openAccountId(anna, "EUR");
            String k1 = UUID.randomUUID().toString();
            String k2 = UUID.randomUUID().toString();

            List<MvcTestResult> answers = atTheSameMoment(() -> closeAccount(anna, k1, a1),
                    () -> closeAccount(anna, k2, a1));

            MvcTestResult closed = answers.get(0).getResponse().getStatus() == 200 ? answers.get(0) : answers.get(1);
            MvcTestResult refused = closed == answers.get(0) ? answers.get(1) : answers.get(0);
            assertThat(closed).hasStatus(200).doesNotContainHeader(REPLAYED);
            assertThat(refused).hasStatus(422).doesNotContainHeader(REPLAYED);
            assertThat(body(refused).path("code").asString()).isEqualTo("ACCOUNT_CLOSED");
            assertThat(getAccount(anna, a1)).isEqualTo(body(closed));
        }

        @Test
        @DisplayName("The one where Anna opened A1 with K1, then sends K1 to close A1. It is refused: key already used for another "
                + "request, and A1 stays open.")
        void refusesAKeyThatOpenedAnAccount() {
            String anna = UUID.randomUUID().toString();
            String k1 = UUID.randomUUID().toString();
            MvcTestResult opened = openAccount(anna, k1, "EUR");
            assertThat(opened).hasStatus(201);
            String a1 = body(opened).required("id").asString();

            MvcTestResult response = closeAccount(anna, k1, a1);

            assertThat(response).hasStatus(422).doesNotContainHeader(REPLAYED);
            assertThat(body(response).path("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
            assertStaysOpen(anna, a1);
        }

        // The API cannot list accounts yet, so "no account is opened" is shown as in open-account Rule 5: the refusal
        // has no Location and no account id.
        @Test
        @DisplayName("The one where Anna closed A1 with K1, then sends K1 to open a EUR account. It is refused: key already used "
                + "for another request, and no account is opened.")
        void refusesToOpenAnAccountWithAKeyThatClosedOne() {
            String anna = UUID.randomUUID().toString();
            String a1 = openAccountId(anna, "EUR");
            String k1 = UUID.randomUUID().toString();
            assertThat(closeAccount(anna, k1, a1)).hasStatus(200);

            MvcTestResult response = openAccount(anna, k1, "EUR");

            assertThat(response).hasStatus(422).doesNotContainHeader(HttpHeaders.LOCATION).doesNotContainHeader(REPLAYED);
            assertThat(body(response).path("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
            assertThat(body(response).has("id")).isFalse();
        }

        @Test
        @DisplayName("The one where Anna sends K3 to close John's account and gets \"account not found\", then sends K3 to close her "
                + "own A2. A2 is closed, because a refused request does not use up its key.")
        void doesNotUseUpTheKeyOfARefusedRequest() {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            String johns = openAccountId(john, "EUR");
            String a2 = openAccountId(anna, "EUR");
            String k3 = UUID.randomUUID().toString();
            MvcTestResult refused = closeAccount(anna, k3, johns);
            assertThat(refused).hasStatus(404);
            assertThat(body(refused).path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");

            MvcTestResult response = closeAccount(anna, k3, a2);

            assertThat(response).hasStatus(200).doesNotContainHeader(REPLAYED);
            assertThat(body(response).required("id").asString()).isEqualTo(a2);
            assertThat(getAccount(anna, a2).required("status").asString()).isEqualTo("CLOSED");
        }

        private void assertStaysOpen(String customerId, String accountId) {
            JsonNode account = getAccount(customerId, accountId);
            assertThat(account.required("status").asString()).isEqualTo("OPEN");
            assertThat(account.has("closedAt")).isFalse();
            assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
        }

        /** Sends both requests at once, and returns their answers in the order given. */
        private List<MvcTestResult> atTheSameMoment(Callable<MvcTestResult> one, Callable<MvcTestResult> other)
                throws Exception {
            CyclicBarrier sameMoment = new CyclicBarrier(2);
            try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<MvcTestResult> oneSent = clients.submit(() -> {
                    sameMoment.await(10, TimeUnit.SECONDS);
                    return one.call();
                });
                Future<MvcTestResult> otherSent = clients.submit(() -> {
                    sameMoment.await(10, TimeUnit.SECONDS);
                    return other.call();
                });
                return List.of(oneSent.get(30, TimeUnit.SECONDS), otherSent.get(30, TimeUnit.SECONDS));
            }
        }

    }

    @Nested
    @DisplayName("Rule 6: Must not leave a closed account as the customer's default")
    class Rule6 {

        @ParameterizedTest(name = "open before: {0}; she closes {1}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # Anna's open EUR accounts before | she closes | afterwards
                A1 (default)                      | A1         | no EUR default; her next EUR account becomes the default
                A1 (default), A2                  | A2         | A1 stays the default
                # A2 opened before A3
                A1 (default), A2, A3              | A1         | A2 becomes the default, the open one opened earliest
                """)
        void movesTheDefaultToTheOpenAccountOpenedEarliest(String openBefore, String closes, String afterwards) {
            String anna = UUID.randomUUID().toString();
            Map<String, String> accounts = new LinkedHashMap<>();
            for (String name : openBefore.replace(" (default)", "").split(", ")) {
                // A second apart, so the order in which they opened is never a tie.
                clock.moveForward(Duration.ofSeconds(1));
                accounts.put(name, openAccountId(anna, "EUR"));
            }
            assertThat(isDefault(anna, accounts.get("A1"))).isTrue();

            assertThat(closeAccount(anna, accounts.get(closes))).hasStatus(200);

            JsonNode closed = getAccount(anna, accounts.get(closes));
            assertThat(closed.required("status").asString()).isEqualTo("CLOSED");
            assertThat(closed.required("isDefault").booleanValue()).isFalse();
            switch (afterwards) {
                case "no EUR default; her next EUR account becomes the default" -> {
                    MvcTestResult next = openAccount(anna, "EUR");
                    assertThat(next).hasStatus(201);
                    assertThat(body(next).required("isDefault").booleanValue()).isTrue();
                    assertThat(isDefault(anna, body(next).required("id").asString())).isTrue();
                }
                case "A1 stays the default" -> assertThat(isDefault(anna, accounts.get("A1"))).isTrue();
                case "A2 becomes the default, the open one opened earliest" -> {
                    assertThat(isDefault(anna, accounts.get("A2"))).isTrue();
                    assertThat(isDefault(anna, accounts.get("A3"))).isFalse();
                }
                default -> throw new IllegalArgumentException(afterwards);
            }
        }

        @Test
        @DisplayName("The one where Anna closes her only EUR account A1 at the same moment as she opens a new one, A2. If the closing "
                + "comes first, A2 is her first open EUR account and becomes the default when it opens. If the opening comes first, A2 "
                + "opens as a second account, and becomes the default when A1 closes. Either way A2 ends as her only EUR default, and a "
                + "closed account is never one.")
        void endsWithTheNewAccountAsTheDefaultWhicheverComesFirst() throws Exception {
            String anna = UUID.randomUUID().toString();
            String a1 = openAccountId(anna, "EUR");
            CyclicBarrier sameMoment = new CyclicBarrier(2);
            Callable<MvcTestResult> close = () -> {
                sameMoment.await(10, TimeUnit.SECONDS);
                return closeAccount(anna, a1);
            };
            Callable<MvcTestResult> open = () -> {
                sameMoment.await(10, TimeUnit.SECONDS);
                return openAccount(anna, "EUR");
            };
            MvcTestResult closing;
            MvcTestResult opening;

            try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<MvcTestResult> closeSent = clients.submit(close);
                Future<MvcTestResult> openSent = clients.submit(open);
                closing = closeSent.get(30, TimeUnit.SECONDS);
                opening = openSent.get(30, TimeUnit.SECONDS);
            }

            assertThat(closing).hasStatus(200);
            assertThat(opening).hasStatus(201);
            String a2 = body(opening).required("id").asString();
            JsonNode closed = getAccount(anna, a1);
            assertThat(closed.required("status").asString()).isEqualTo("CLOSED");
            assertThat(closed.required("isDefault").booleanValue()).isFalse();
            assertThat(isDefault(anna, a2)).isTrue();
        }

        @Test
        @DisplayName("The one where Anna closes her EUR default. Her USD default stays the same.")
        void keepsTheDefaultInAnotherCurrency() {
            String anna = UUID.randomUUID().toString();
            String eurDefault = openAccountId(anna, "EUR");
            String usdDefault = openAccountId(anna, "USD");
            assertThat(isDefault(anna, usdDefault)).isTrue();

            assertThat(closeAccount(anna, eurDefault)).hasStatus(200);

            assertThat(isDefault(anna, usdDefault)).isTrue();
        }

    }

    @Nested
    @DisplayName("Rule 7: Must not count a closed account toward the account limit")
    class Rule7 {

        // The limit is 5 open accounts per currency. The closed accounts are opened and closed first, so that setting up
        // 5 open ones never meets the limit.
        @ParameterizedTest(name = "{0} open and {1} closed EUR, requests {2}: {3}")
        @CsvSource(delimiter = '|', textBlock = """
                # open EUR | closed EUR | request  | outcome
                4          | 1          | open EUR | opened, the fifth open one
                # at the limit
                5          | 1          | open EUR | refused, no account created
                """)
        void countsOnlyOpenAccountsTowardTheLimit(int openEur, int closedEur, String request, String outcome) {
            String anna = UUID.randomUUID().toString();
            for (int i = 0; i < closedEur; i++) {
                assertThat(closeAccount(anna, openAccountId(anna, "EUR"))).hasStatus(200);
            }
            for (int i = 0; i < openEur; i++) {
                openAccountId(anna, "EUR");
            }

            MvcTestResult response = openAccount(anna, request.substring("open ".length()));

            switch (outcome) {
                case "opened, the fifth open one" -> {
                    assertThat(response).hasStatus(201);
                    JsonNode account = getAccount(anna, body(response).required("id").asString());
                    assertThat(account.required("currency").asString()).isEqualTo("EUR");
                    assertThat(account.required("status").asString()).isEqualTo("OPEN");
                }
                case "refused, no account created" -> {
                    assertThat(response).hasStatus(422).doesNotContainHeader(HttpHeaders.LOCATION);
                    assertThat(body(response).path("code").asString()).isEqualTo("ACCOUNT_LIMIT_REACHED");
                    assertThat(body(response).has("id")).isFalse();
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

    }

    private String openAccountId(String customerId, String currency) {
        MvcTestResult opened = openAccount(customerId, currency);
        assertThat(opened).hasStatus(201);
        return body(opened).required("id").asString();
    }

    private boolean isDefault(String customerId, String accountId) {
        return getAccount(customerId, accountId).required("isDefault").booleanValue();
    }

    private MvcTestResult openAccount(String customerId, String currency) {
        return openAccount(customerId, UUID.randomUUID().toString(), currency);
    }

    private MvcTestResult openAccount(String customerId, String idempotencyKey, String currency) {
        return mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .header(IDEMPOTENCY_KEY, idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"currency": "%s"}""".formatted(currency))
                .exchange();
    }

    /** Closing is a command on the account, not a delete: a closed account stays, with its history. */
    private MvcTestResult closeAccount(String customerId, String accountId) {
        return closeAccountWith(TestTokens.tokenFor(customerId), accountId);
    }

    private MvcTestResult closeAccount(String customerId, String idempotencyKey, String accountId) {
        return closeAccountWith(TestTokens.tokenFor(customerId), idempotencyKey, accountId);
    }

    /** Sends no Authorization header when {@code token} is null. */
    private MvcTestResult closeAccountWith(String token, String accountId) {
        return closeAccountWith(token, UUID.randomUUID().toString(), accountId);
    }

    /** Sends no Authorization header when {@code token} is null, and no Idempotency-Key when {@code idempotencyKey} is. */
    private MvcTestResult closeAccountWith(String token, String idempotencyKey, String accountId) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (idempotencyKey != null) {
            headers.set(IDEMPOTENCY_KEY, idempotencyKey);
        }
        return mvc.post().uri("/api/v1/accounts/{id}/close", accountId).headers(headers).exchange();
    }

    /** A new key, unique like every other: a random UUID padded to {@code length} characters. */
    private static String keyOfLength(int length) {
        String key = UUID.randomUUID() + "k".repeat(length);
        return key.substring(0, length);
    }

    private JsonNode getAccount(String customerId, String accountId) {
        MvcTestResult response = requestAccount(customerId, accountId);
        assertThat(response).hasStatus(200);
        return body(response);
    }

    private MvcTestResult requestAccount(String customerId, String accountId) {
        return mvc.get().uri("/api/v1/accounts/{id}", accountId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .exchange();
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

}
