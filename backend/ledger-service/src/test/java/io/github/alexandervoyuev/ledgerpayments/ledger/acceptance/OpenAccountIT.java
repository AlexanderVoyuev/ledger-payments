package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.stream.Stream;

import io.github.alexandervoyuev.ledgerpayments.ledger.TestTokens;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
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
@Import({ TestcontainersConfiguration.class, TestTokens.class })
class OpenAccountIT {

    private final MockMvcTester mvc;

    private final JsonMapper json;

    OpenAccountIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json) {
        this.mvc = mvc;
        this.json = json;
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

    private MvcTestResult openAccount(String customerId, String currency) {
        String request = currency == null ? "{}" : """
                {"currency": "%s"}""".formatted(currency);
        return mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request)
                .exchange();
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
