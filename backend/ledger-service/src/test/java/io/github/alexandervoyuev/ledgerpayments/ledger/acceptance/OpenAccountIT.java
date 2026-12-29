package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock.MovableClock;

import io.github.alexandervoyuev.ledgerpayments.ledger.TestTokens;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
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
 * Acceptance tests for {@code docs/specs/open-account.md}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class OpenAccountIT {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private static final String REPLAYED = "Idempotent-Replayed";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final MovableClock clock;

    OpenAccountIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired MovableClock clock) {
        this.mvc = mvc;
        this.json = json;
        this.clock = clock;
    }

    @Nested
    @DisplayName("Rule 1: Must open an account in exactly one supported currency")
    class Rule1 {

        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', nullValues = "none", textBlock = """
                # requested currency | outcome | opening balance in minor units
                EUR                  | opened  | 0
                USD                  | opened  | 0
                # real, but not supported
                GBP                  | refused | none
                none                 | refused | none
                """)
        void opensOnlyInASupportedCurrency(String currency, String outcome, Long openingBalanceMinor) {
            String customerId = UUID.randomUUID().toString();

            MvcTestResult response = openAccount(customerId, currency);

            if (outcome.equals("opened")) {
                assertThat(response).hasStatus(201);
                JsonNode account = getAccount(customerId, body(response).required("id").asString());
                assertThat(account.required("currency").asString()).isEqualTo(currency);
                assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(openingBalanceMinor);
                assertThat(account.required("availableBalanceMinor").longValue()).isEqualTo(openingBalanceMinor);
            } else {
                assertThat(response).hasStatus(400);
                assertThat(body(response).path("code").asString()).isEqualTo("VALIDATION_FAILED");
                assertThat(response).doesNotContainHeader(HttpHeaders.LOCATION);
                assertThat(body(response).has("id")).isFalse();
            }
        }

    }

    @Nested
    @DisplayName("Rule 2: Must start open and with a zero balance")
    class Rule2 {

        // "No postings" and the counter-example move to the booking story, see the spec.
        @Test
        @DisplayName("The one where Anna opens a EUR account, looks at it straight away, and sees it open with a balance of "
                + "0.00 EUR and no postings.")
        void startsOpenWithAZeroBalance() {
            String anna = UUID.randomUUID().toString();

            MvcTestResult response = openAccount(anna, "EUR");

            assertThat(response).hasStatus(201);
            JsonNode account = getAccount(anna, body(response).required("id").asString());
            assertThat(account.path("status").asString()).isEqualTo("OPEN");
            assertThat(account.required("currency").asString()).isEqualTo("EUR");
            assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
            assertThat(account.required("availableBalanceMinor").longValue()).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 3: Must belong to the customer who opens it")
    class Rule3 {

        // The API has no owner field: the owner is the customer who can read the account.
        @Test
        @DisplayName("The one where Anna opens an account and becomes its owner. The owner is taken from her verified identity, "
                + "never from the request.")
        void belongsToTheSignedInCustomer() {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();

            MvcTestResult response = mvc.post().uri("/api/v1/accounts")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(anna))
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"currency": "EUR", "ownerId": "%s"}""".formatted(john))
                    .exchange();

            assertThat(response).hasStatus(201);
            String accountId = body(response).required("id").asString();
            assertThat(getAccount(anna, accountId).required("id").asString()).isEqualTo(accountId);
            MvcTestResult readByJohn = requestAccount(john, accountId);
            assertThat(readByJohn).hasStatus(404);
            assertThat(body(readByJohn).path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");
        }

        // Balances that differ need bookings, so until then both are 0.00 EUR.
        @Test
        @DisplayName("The one where Anna already has a EUR account and opens a second one. Both exist, each with its own balance.")
        void opensASecondAccountInTheSameCurrency() {
            String anna = UUID.randomUUID().toString();
            MvcTestResult first = openAccount(anna, "EUR");
            assertThat(first).hasStatus(201);

            MvcTestResult second = openAccount(anna, "EUR");

            assertThat(second).hasStatus(201);
            String firstId = body(first).required("id").asString();
            String secondId = body(second).required("id").asString();
            assertThat(secondId).isNotEqualTo(firstId);
            JsonNode firstAccount = getAccount(anna, firstId);
            assertThat(firstAccount.required("id").asString()).isEqualTo(firstId);
            assertThat(firstAccount.required("currency").asString()).isEqualTo("EUR");
            assertThat(firstAccount.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
            JsonNode secondAccount = getAccount(anna, secondId);
            assertThat(secondAccount.required("id").asString()).isEqualTo(secondId);
            assertThat(secondAccount.required("currency").asString()).isEqualTo("EUR");
            assertThat(secondAccount.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
        }

        @Test
        @DisplayName("The one where someone who is not signed in asks to open an account. It is refused, and no account is created.")
        void refusesSomeoneWhoIsNotSignedIn() {
            MvcTestResult response = mvc.post().uri("/api/v1/accounts")
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"currency": "EUR"}""")
                    .exchange();

            assertThat(response).hasStatus(401);
            assertThat(body(response).path("code").asString()).isEqualTo("UNAUTHENTICATED");
            assertThat(response).doesNotContainHeader(HttpHeaders.LOCATION);
            assertThat(body(response).has("id")).isFalse();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidTokens")
        @DisplayName("The one where someone asks to open an account with an invalid token: expired, or not signed by our "
                + "identity provider. It is refused in the same way as someone who is not signed in, and no account is created.")
        void refusesAnInvalidToken(String token) {
            MvcTestResult response = mvc.post().uri("/api/v1/accounts")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"currency": "EUR"}""")
                    .exchange();

            assertThat(response).hasStatus(401);
            assertThat(body(response).path("code").asString()).isEqualTo("UNAUTHENTICATED");
            assertThat(response).doesNotContainHeader(HttpHeaders.LOCATION);
            assertThat(body(response).has("id")).isFalse();
        }

        static Stream<Named<String>> invalidTokens() {
            String anna = UUID.randomUUID().toString();
            return Stream.of(
                    Named.of("expired", TestTokens.expiredTokenFor(anna)),
                    Named.of("not signed by our identity provider", TestTokens.tokenSignedByAnotherKeyFor(anna)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("tokensWithoutACustomerId")
        @DisplayName("The one where someone asks to open an account with a token that is validly signed but carries no "
                + "customer id. It is refused in the same way as someone who is not signed in, and no account is created.")
        void refusesATokenWithoutACustomerId(String token) {
            MvcTestResult response = mvc.post().uri("/api/v1/accounts")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"currency": "EUR"}""")
                    .exchange();

            assertThat(response).hasStatus(401);
            assertThat(body(response).path("code").asString()).isEqualTo("UNAUTHENTICATED");
            assertThat(response).doesNotContainHeader(HttpHeaders.LOCATION);
            assertThat(body(response).has("id")).isFalse();
        }

        static Stream<Named<String>> tokensWithoutACustomerId() {
            return Stream.of(
                    Named.of("no customer id", TestTokens.tokenWithoutCustomerId()),
                    Named.of("an empty customer id", TestTokens.tokenFor("")));
        }

        @Test
        @DisplayName("The one where someone asks to open an account with a token that is validly signed but whose customer id "
                + "is not a UUID, such as \"anna\". It is refused in the same way as someone who is not signed in, and no "
                + "account is created.")
        void refusesACustomerIdThatIsNotAUuid() {
            MvcTestResult response = mvc.post().uri("/api/v1/accounts")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor("anna"))
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"currency": "EUR"}""")
                    .exchange();

            assertThat(response).hasStatus(401);
            assertThat(body(response).path("code").asString()).isEqualTo("UNAUTHENTICATED");
            assertThat(response).doesNotContainHeader(HttpHeaders.LOCATION);
            assertThat(body(response).has("id")).isFalse();
        }

    }

    @Nested
    @DisplayName("Rule 4: Must show an account and its balance only to its owner")
    class Rule4 {

        // Anna's account has had no bookings, so its balance is 0.00 EUR.
        @ParameterizedTest(name = "{0} asks for {1}: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # who asks | account        | outcome
                Anna       | her own        | shown
                John       | Anna's         | account not found
                # the same answer as above
                John       | does not exist | account not found
                """)
        void showsAnAccountOnlyToItsOwner(String whoAsks, String account, String outcome) {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            MvcTestResult opened = openAccount(anna, "EUR");
            assertThat(opened).hasStatus(201);
            String annasAccount = body(opened).required("id").asString();
            String asker = switch (whoAsks) {
                case "Anna" -> anna;
                case "John" -> john;
                default -> throw new IllegalArgumentException(whoAsks);
            };
            String accountId = switch (account) {
                case "her own", "Anna's" -> annasAccount;
                case "does not exist" -> UUID.randomUUID().toString();
                default -> throw new IllegalArgumentException(account);
            };

            MvcTestResult response = requestAccount(asker, accountId);

            if (outcome.equals("shown")) {
                assertThat(response).hasStatus(200);
                JsonNode shown = body(response);
                assertThat(shown.required("id").asString()).isEqualTo(annasAccount);
                assertThat(shown.required("currency").asString()).isEqualTo("EUR");
                assertThat(shown.required("status").asString()).isEqualTo("OPEN");
                assertThat(shown.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
                assertThat(shown.required("availableBalanceMinor").longValue()).isEqualTo(0L);
            } else {
                assertThat(response).hasStatus(404);
                JsonNode problem = body(response);
                assertThat(problem.path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");
                // Only the id the caller sent may differ, so an existing account cannot be told from a missing one.
                assertThat(problem.path("detail").asString()).isEqualTo("Account " + accountId + " was not found");
                assertThat(problem.has("currency")).isFalse();
                assertThat(problem.has("ledgerBalanceMinor")).isFalse();
                assertThat(problem.has("availableBalanceMinor")).isFalse();
            }
        }

    }

    @Nested
    @DisplayName("Rule 5: Must open at most one account per request key and customer")
    class Rule5 {

        // Before every row, Anna first sent key K1 to open a EUR account, and account A1 was opened. Keys are fresh for
        // every row, because nothing rolls back. The API cannot list accounts yet, so "still only A1" is shown by the
        // repeat answering with A1.
        @ParameterizedTest(name = "{0}, {1}, {2}, {3} later: {4}")
        @CsvSource(delimiter = '|', textBlock = """
                # customer | key       | currency | later   | outcome
                # a retry, for example after a lost response
                Anna       | K1        | EUR      | PT0S    | first response again
                Anna       | K1        | USD      | PT0S    | refused: key already used
                # just more than 24 hours later: the key is no longer remembered
                Anna       | K1        | EUR      | PT24H1S | opened
                Anna       | K2        | EUR      | PT0S    | opened
                # keys are separate per customer
                John       | K1        | EUR      | PT0S    | opened
                Anna       | none      | EUR      | PT0S    | refused: no key
                # a blank key is refused in the same way as no key
                Anna       | empty     | EUR      | PT0S    | refused: no key
                Anna       | spaces    | EUR      | PT0S    | refused: no key
                # the longest key allowed, and one character more
                Anna       | 255 chars | EUR      | PT0S    | opened
                Anna       | 256 chars | EUR      | PT0S    | refused: no key
                """)
        void opensAtMostOneAccountPerKeyAndCustomer(String customer, String key, String currency, Duration later,
                String outcome) {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            String k1 = UUID.randomUUID().toString();
            MvcTestResult first = openAccount(anna, k1, "EUR");
            assertThat(first).hasStatus(201).doesNotContainHeader(REPLAYED);
            String a1 = body(first).required("id").asString();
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
            clock.moveForward(later);

            MvcTestResult next = openAccount(sender, sentKey, currency);

            switch (outcome) {
                case "first response again" -> {
                    assertThat(next).hasStatus(201).hasHeader(REPLAYED, "true")
                            .hasHeader(HttpHeaders.LOCATION, first.getResponse().getHeader(HttpHeaders.LOCATION));
                    assertThat(body(next)).isEqualTo(body(first));
                    assertThat(body(next).required("id").asString()).isEqualTo(a1);
                }
                case "refused: key already used" -> {
                    assertThat(next).hasStatus(422).doesNotContainHeader(HttpHeaders.LOCATION);
                    assertThat(body(next).path("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                    assertThat(body(next).has("id")).isFalse();
                }
                case "opened" -> {
                    assertThat(next).hasStatus(201).doesNotContainHeader(REPLAYED);
                    String opened = body(next).required("id").asString();
                    assertThat(opened).isNotEqualTo(a1);
                    JsonNode account = getAccount(sender, opened);
                    assertThat(account.required("currency").asString()).isEqualTo(currency);
                    assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
                }
                case "refused: no key" -> {
                    assertThat(next).hasStatus(400).doesNotContainHeader(HttpHeaders.LOCATION);
                    assertThat(body(next).path("code").asString()).isEqualTo("VALIDATION_FAILED");
                    assertThat(body(next).has("id")).isFalse();
                }
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        @Test
        @DisplayName("The one where Anna's first request and its retry arrive at the same moment. One account is opened, and "
                + "both get the same answer.")
        void opensOneAccountForARequestAndItsRetryAtTheSameMoment() throws Exception {
            String anna = UUID.randomUUID().toString();
            String key = UUID.randomUUID().toString();
            CyclicBarrier sameMoment = new CyclicBarrier(2);
            Callable<MvcTestResult> send = () -> {
                sameMoment.await(10, TimeUnit.SECONDS);
                return openAccount(anna, key, "EUR");
            };
            MvcTestResult first;
            MvcTestResult retry;

            try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<MvcTestResult> firstSent = clients.submit(send);
                Future<MvcTestResult> retrySent = clients.submit(send);
                first = firstSent.get(30, TimeUnit.SECONDS);
                retry = retrySent.get(30, TimeUnit.SECONDS);
            }

            // Two opened accounts would have two different ids.
            assertThat(first).hasStatus(201);
            assertThat(retry).hasStatus(201);
            assertThat(body(retry).required("id").asString()).isEqualTo(body(first).required("id").asString());
            assertThat(body(retry)).isEqualTo(body(first));
        }

        @Test
        @DisplayName("The one where Anna sends K3 for GBP and is refused, then sends K3 for EUR. The account is opened, because "
                + "an invalid request does not use up its key.")
        void doesNotUseUpTheKeyOfARefusedRequest() {
            String anna = UUID.randomUUID().toString();
            String k3 = UUID.randomUUID().toString();
            MvcTestResult refused = openAccount(anna, k3, "GBP");
            assertThat(refused).hasStatus(400);
            assertThat(body(refused).path("code").asString()).isEqualTo("VALIDATION_FAILED");

            MvcTestResult opened = openAccount(anna, k3, "EUR");

            assertThat(opened).hasStatus(201).doesNotContainHeader(REPLAYED);
            JsonNode account = getAccount(anna, body(opened).required("id").asString());
            assertThat(account.required("currency").asString()).isEqualTo("EUR");
            assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 6: Must not let a customer exceed their account limit")
    class Rule6 {

        // The default limit is 5 accounts per currency. Closing is out of scope, so every account Anna opened is open.
        @ParameterizedTest(name = "{0} EUR and {1} USD open, requests {2}: {3}")
        @CsvSource(delimiter = '|', textBlock = """
                # open EUR | open USD | request | outcome
                4          | 0        | EUR     | opened
                # at the limit
                5          | 0        | EUR     | refused
                # the limit is per currency
                5          | 0        | USD     | opened
                """)
        void keepsACustomerWithinTheAccountLimit(int openEur, int openUsd, String request, String outcome) {
            String anna = UUID.randomUUID().toString();
            openAccounts(anna, "EUR", openEur);
            openAccounts(anna, "USD", openUsd);

            MvcTestResult response = openAccount(anna, request);

            if (outcome.equals("opened")) {
                assertThat(response).hasStatus(201);
                JsonNode account = getAccount(anna, body(response).required("id").asString());
                assertThat(account.required("currency").asString()).isEqualTo(request);
                assertThat(account.required("status").asString()).isEqualTo("OPEN");
                assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
            } else {
                assertAccountLimitReached(response);
            }
        }

        @Test
        @DisplayName("The one where Anna has 4 EUR accounts and sends two different requests for EUR at the same moment. One is "
                + "opened and the other is refused.")
        void opensOnlyOneOfTwoRequestsAtTheSameMomentForTheLastPlace() throws Exception {
            String anna = UUID.randomUUID().toString();
            openAccounts(anna, "EUR", 4);
            CyclicBarrier sameMoment = new CyclicBarrier(2);
            Callable<MvcTestResult> send = () -> {
                sameMoment.await(10, TimeUnit.SECONDS);
                return openAccount(anna, UUID.randomUUID().toString(), "EUR");
            };
            MvcTestResult one;
            MvcTestResult other;

            try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<MvcTestResult> oneSent = clients.submit(send);
                Future<MvcTestResult> otherSent = clients.submit(send);
                one = oneSent.get(30, TimeUnit.SECONDS);
                other = otherSent.get(30, TimeUnit.SECONDS);
            }

            MvcTestResult opened = one.getResponse().getStatus() == 201 ? one : other;
            MvcTestResult refused = opened == one ? other : one;
            assertThat(opened).hasStatus(201);
            assertThat(getAccount(anna, body(opened).required("id").asString()).required("currency").asString())
                    .isEqualTo("EUR");
            assertAccountLimitReached(refused);
        }

        @Test
        @DisplayName("The one where Anna has 5 EUR accounts and retries the request that opened the fifth, with the same key. "
                + "She gets the first response again, not a refusal.")
        void repeatsTheFirstResponseToARetryAtTheLimit() {
            String anna = UUID.randomUUID().toString();
            openAccounts(anna, "EUR", 4);
            String fifthKey = UUID.randomUUID().toString();
            MvcTestResult fifth = openAccount(anna, fifthKey, "EUR");
            assertThat(fifth).hasStatus(201).doesNotContainHeader(REPLAYED);

            MvcTestResult retry = openAccount(anna, fifthKey, "EUR");

            assertThat(retry).hasStatus(201).hasHeader(REPLAYED, "true")
                    .hasHeader(HttpHeaders.LOCATION, fifth.getResponse().getHeader(HttpHeaders.LOCATION));
            assertThat(body(retry)).isEqualTo(body(fifth));
        }

        private void openAccounts(String customerId, String currency, int count) {
            for (int i = 0; i < count; i++) {
                assertThat(openAccount(customerId, currency)).hasStatus(201);
            }
        }

        private void assertAccountLimitReached(MvcTestResult response) {
            assertThat(response).hasStatus(422).doesNotContainHeader(HttpHeaders.LOCATION);
            assertThat(body(response).path("code").asString()).isEqualTo("ACCOUNT_LIMIT_REACHED");
            assertThat(body(response).has("id")).isFalse();
        }

    }

    @Nested
    @DisplayName("Rule 7: Must make a customer's first account in a currency their default for that currency")
    class Rule7 {

        // The API shows the default as "isDefault" on the account, decided while writing this test.
        @Test
        @DisplayName("The one where Anna opens her first EUR account. It becomes her default EUR account, where money sent to "
                + "her by name or email will arrive.")
        void makesTheFirstAccountInACurrencyTheDefault() {
            String anna = UUID.randomUUID().toString();

            MvcTestResult response = openAccount(anna, "EUR");

            assertThat(response).hasStatus(201);
            assertThat(body(response).required("isDefault").booleanValue()).isTrue();
            JsonNode account = getAccount(anna, body(response).required("id").asString());
            assertThat(account.required("currency").asString()).isEqualTo("EUR");
            assertThat(account.required("isDefault").booleanValue()).isTrue();
        }

        @Test
        @DisplayName("The one where Anna, who has a default EUR account, opens her first USD account. It becomes her default for "
                + "USD, and the EUR default stays the same.")
        void makesTheFirstAccountInAnotherCurrencyItsDefault() {
            String anna = UUID.randomUUID().toString();
            MvcTestResult eur = openAccount(anna, "EUR");
            assertThat(eur).hasStatus(201);
            String eurId = body(eur).required("id").asString();
            assertThat(getAccount(anna, eurId).required("isDefault").booleanValue()).isTrue();

            MvcTestResult usd = openAccount(anna, "USD");

            assertThat(usd).hasStatus(201);
            JsonNode usdAccount = getAccount(anna, body(usd).required("id").asString());
            assertThat(usdAccount.required("currency").asString()).isEqualTo("USD");
            assertThat(usdAccount.required("isDefault").booleanValue()).isTrue();
            JsonNode eurAccount = getAccount(anna, eurId);
            assertThat(eurAccount.required("currency").asString()).isEqualTo("EUR");
            assertThat(eurAccount.required("isDefault").booleanValue()).isTrue();
        }

        @Test
        @DisplayName("The one where Anna opens a second EUR account. The first one stays the default.")
        void keepsTheFirstAccountAsTheDefault() {
            String anna = UUID.randomUUID().toString();
            MvcTestResult first = openAccount(anna, "EUR");
            assertThat(first).hasStatus(201);
            String firstId = body(first).required("id").asString();

            MvcTestResult second = openAccount(anna, "EUR");

            assertThat(second).hasStatus(201);
            assertThat(body(second).required("isDefault").booleanValue()).isFalse();
            JsonNode secondAccount = getAccount(anna, body(second).required("id").asString());
            assertThat(secondAccount.required("currency").asString()).isEqualTo("EUR");
            assertThat(secondAccount.required("isDefault").booleanValue()).isFalse();
            JsonNode firstAccount = getAccount(anna, firstId);
            assertThat(firstAccount.required("isDefault").booleanValue()).isTrue();
        }

    }

    @Nested
    @DisplayName("Rule 8: Must show a customer's account to a trusted service")
    class Rule8 {

        @ParameterizedTest(name = "{0} asks for {1}: {2}")
        @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
                # who asks          | account                                     | outcome            | owner | currency | status | available, minor units
                transfers-service   | Anna's open EUR account, holding 100.00 EUR | shown              | Anna  | EUR      | OPEN   | 10000
                transfers-service   | John's closed USD account                   | shown              | John  | USD      | CLOSED | 0
                transfers-service   | a fee account                               | account not found  | -     | -        | -      | -
                transfers-service   | a settlement account                        | account not found  | -     | -        | -      | -
                # the same answer as above
                transfers-service   | does not exist                              | account not found  | -     | -        | -      | -
                Anna                | Anna's open EUR account, holding 100.00 EUR | missing permission | -     | -        | -      | -
                someone             | Anna's open EUR account, holding 100.00 EUR | not signed in      | -     | -        | -      | -
                """)
        void showsACustomersAccountToATrustedService(String whoAsks, String account, String outcome, String owner,
                String currency, String status, Long availableMinor) {
            String anna = UUID.randomUUID().toString();
            String john = UUID.randomUUID().toString();
            String accountId = switch (account) {
                case "Anna's open EUR account, holding 100.00 EUR" -> {
                    String annas = openAccountId(anna, "EUR");
                    fundWith100Euros(annas);
                    yield annas;
                }
                case "John's closed USD account" -> {
                    String johns = openAccountId(john, "USD");
                    closeAccount(john, johns);
                    yield johns;
                }
                case "a fee account" -> bankAccountId("FEE");
                case "a settlement account" -> bankAccountId("SETTLEMENT");
                case "does not exist" -> UUID.randomUUID().toString();
                default -> throw new IllegalArgumentException(account);
            };
            HttpHeaders signIn = new HttpHeaders();
            switch (whoAsks) {
                case "transfers-service" -> signIn.setBearerAuth(TestTokens.serviceTokenFor("transfers-service"));
                case "Anna" -> signIn.setBearerAuth(TestTokens.tokenFor(anna));
                case "someone" -> { }
                default -> throw new IllegalArgumentException(whoAsks);
            }

            MvcTestResult response = mvc.get().uri("/internal/customer-accounts/{id}", accountId)
                    .headers(signIn)
                    .exchange();

            switch (outcome) {
                case "shown" -> {
                    assertThat(response).hasStatus(200);
                    JsonNode shown = body(response);
                    assertThat(shown.required("id").asString()).isEqualTo(accountId);
                    assertThat(shown.required("ownerId").asString()).isEqualTo(owner.equals("Anna") ? anna : john);
                    assertThat(shown.required("currency").asString()).isEqualTo(currency);
                    assertThat(shown.required("status").asString()).isEqualTo(status);
                    assertThat(shown.required("availableBalanceMinor").longValue()).isEqualTo(availableMinor);
                }
                case "account not found" -> {
                    assertRefused(response, 404, "ACCOUNT_NOT_FOUND");
                    // Only the id the caller sent may differ, so a bank account cannot be told from a missing one.
                    assertThat(body(response).path("detail").asString())
                            .isEqualTo("Account " + accountId + " was not found");
                }
                case "missing permission" -> assertRefused(response, 403, "MISSING_PERMISSION");
                case "not signed in" -> assertRefused(response, 401, "UNAUTHENTICATED");
                default -> throw new IllegalArgumentException(outcome);
            }
        }

        private void assertRefused(MvcTestResult response, int status, String code) {
            assertThat(response).hasStatus(status);
            assertThat(body(response).path("code").asString()).isEqualTo(code);
            assertThat(body(response).has("ownerId")).isFalse();
            assertThat(body(response).has("availableBalanceMinor")).isFalse();
        }

        private String openAccountId(String customerId, String currency) {
            MvcTestResult opened = openAccount(customerId, currency);
            assertThat(opened).hasStatus(201);
            return body(opened).required("id").asString();
        }

        private void closeAccount(String customerId, String accountId) {
            assertThat(mvc.post().uri("/api/v1/accounts/{id}/close", accountId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                    .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                    .exchange()).hasStatus(200);
        }

        /** The first money: a bank officer books it from SETTLEMENT ({@code book-journal-entry.md} Rule 7). */
        private void fundWith100Euros(String accountId) {
            assertThat(mvc.post().uri("/internal/bookings")
                    .header(HttpHeaders.AUTHORIZATION,
                            "Bearer " + TestTokens.officerTokenFor(UUID.randomUUID().toString()))
                    .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"kind": "FIRST_MONEY", "postings": [
                              {"accountId": "%s", "amountMinor": -10000, "currency": "EUR"},
                              {"accountId": "%s", "amountMinor": 10000, "currency": "EUR"}]}"""
                            .formatted(bankAccountId("SETTLEMENT"), accountId))
                    .exchange()).hasStatus(201);
        }

        private String bankAccountId(String kind) {
            MvcTestResult found = mvc.get().uri("/internal/accounts?kind={kind}&currency=EUR", kind)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor("transfers-service"))
                    .exchange();
            assertThat(found).hasStatus(200);
            return body(found).required("items").get(0).required("id").asString();
        }

    }

    private MvcTestResult openAccount(String customerId, String currency) {
        return openAccount(customerId, UUID.randomUUID().toString(), currency);
    }

    /** Sends no {@code Idempotency-Key} header when {@code idempotencyKey} is null. */
    private MvcTestResult openAccount(String customerId, String idempotencyKey, String currency) {
        String request = currency == null ? "{}" : """
                {"currency": "%s"}""".formatted(currency);
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TestTokens.tokenFor(customerId));
        if (idempotencyKey != null) {
            headers.set(IDEMPOTENCY_KEY, idempotencyKey);
        }
        return mvc.post().uri("/api/v1/accounts")
                .headers(headers)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request)
                .exchange();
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
