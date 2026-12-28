package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.KeycloakTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.KeycloakTestcontainersConfiguration.KeycloakContainer;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Acceptance tests for {@code docs/specs/sign-in.md}. They register and sign in on the pages of a real identity provider, as
 * a browser would, and use its tokens at the ledger.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class,
        KeycloakTestcontainersConfiguration.class })
@ExtendWith(LedgerInvariants.class)
class SignInIT {

    /** The bank's UI, as the identity provider knows it, and the address where it returns a customer. */
    private static final String WEB_UI = "web-ui";

    private static final String WEB_UI_ADDRESS = "http://localhost:5173/";

    private static final String PASSWORD = "correct-horse-battery-1";

    /** Of the customers and the officer that the setup prepares. */
    private static final String DEMO_PASSWORD = "demo-password-for-local-use";

    /** The bank officer that the setup prepares. */
    private static final String OFFICER = "officer.demo@example.com";

    private static final String TRANSFERS_SERVICE = "transfers-service";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final KeycloakContainer keycloak;

    SignInIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired KeycloakContainer keycloak) {
        this.mvc = mvc;
        this.json = json;
        this.keycloak = keycloak;
    }

    @Nested
    @DisplayName("Rule 1: Must let a customer register and sign in with an email, without our services seeing the password")
    class Rule1 {

        // She signs in with a new browser, so it is the email and password that let her in, not the registration before it.
        @Test
        @DisplayName("The one where Anna registers with anna@example.com and a password, signs in, and opens her first EUR account "
                + "at 0.00 EUR.")
        void registersSignsInAndOpensAnAccount() {
            String anna = "anna@example.com";
            register(anna);

            String token = tokenFor(signIn(anna, PASSWORD, "openid"));

            JsonNode account = openEurAccount(token);
            assertThat(account.required("currency").asString()).isEqualTo("EUR");
            assertThat(account.required("status").asString()).isEqualTo("OPEN");
            assertThat(account.required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
            assertThat(account.required("availableBalanceMinor").longValue()).isEqualTo(0L);
        }

        @Test
        @DisplayName("The one where Anna gives a wrong password, or an email nobody registered. Both get the same answer, so signing "
                + "in tells nobody who is a customer.")
        void answersAWrongPasswordAndAnUnknownEmailTheSame() {
            String anna = newEmail("anna");
            register(anna);

            Page wrongPassword = signIn(anna, "wrong-password-1", "openid");
            Page unknownEmail = signIn(newEmail("nobody"), PASSWORD, "openid");

            assertThat(wrongPassword.text()).contains("Invalid username or password.");
            assertThat(unknownEmail.text()).isEqualTo(wrongPassword.text());
            assertThat(wrongPassword.status()).isEqualTo(200);
            assertThat(unknownEmail.status()).isEqualTo(200);
        }

        // The same email registers afterwards, so the refused attempt left no customer behind.
        @Test
        @DisplayName("The one where Anna chooses a password of 11 characters. It is refused and she is not registered. With one of 12 "
                + "characters she is.")
        void refusesAPasswordOfLessThanTwelveCharacters() {
            String anna = newEmail("anna");

            Page elevenCharacters = register(anna, "abcdefghijk");

            assertThat(elevenCharacters.isBackAtTheBank()).as("registered with 11 characters").isFalse();
            assertThat(elevenCharacters.text()).contains("minimum length 12");
            assertThat(register(anna, "abcdefghijkl").isBackAtTheBank()).as("registered with 12 characters").isTrue();
        }

        // The officer's first money (book-journal-entry.md Rule 7) is what a customer would want most: 100.00 EUR from
        // SETTLEMENT. They are refused before any account is looked at, so the id of SETTLEMENT does not matter.
        @Test
        @DisplayName("Counter-example: The one where someone registers and hopes to become a bank officer. Registering only ever "
                + "makes a customer; an officer is set up by the bank.")
        void neverMakesABankOfficerOfSomeoneWhoRegisters() {
            String someone = newEmail("someone");
            register(someone);

            assertThat(permissionsWhenAskingFor("ledger:admin", someone)).doesNotContain("ledger:admin");

            String token = tokenFor(signIn(someone, PASSWORD, "openid"));
            String accountId = openEurAccount(token).required("id").asString();
            MvcTestResult firstMoney = mvc.post().uri("/internal/bookings")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"kind": "FIRST_MONEY", "postings": [
                              {"accountId": "%s", "amountMinor": -10000, "currency": "EUR"},
                              {"accountId": "%s", "amountMinor": 10000, "currency": "EUR"}]}"""
                            .formatted(UUID.randomUUID(), accountId))
                    .exchange();
            assertThat(firstMoney).hasStatus(403);
            assertThat(body(firstMoney).path("code").asString()).isEqualTo("MISSING_PERMISSION");
            assertThat(getAccount(token, accountId).required("ledgerBalanceMinor").longValue()).isEqualTo(0L);
        }

    }

    @Nested
    @DisplayName("Rule 2: Must know each customer, bank officer and service by an id that never changes")
    class Rule2 {

        // T1 is Anna −50.50, John +50.00, FEE +0.50. After a setup from nothing nobody who registered can sign in (Q5), so FEE
        // tells whether T1 was booked twice.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # what changes                                              | outcome
                Anna changes her email                                      | the same customer; she still sees her account with 100.00 EUR
                Anna changes her password                                   | the same customer
                `transfers-service` gets a new password of its own          | the same service; T1 sent again gets the booking it already has
                the identity provider is set up again from nothing          | `transfers-service` is still the same service; T1 sent again gets the booking it already has
                the same, and a bank officer sends Anna's first money again | still the same officer; it gets the booking it already has, and Anna has 100.00 EUR, not 200.00 EUR
                """)
        void keepsTheIdWhateverElseChanges(String change, String outcome) {
            switch (change) {
                case "Anna changes her email" -> {
                    String email = newEmail("anna");
                    String anna = openFundedAccount(email);
                    String newEmail = newEmail("anna-new");
                    changeEmail(email, newEmail);
                    assertThat(balance(tokenFor(signIn(newEmail, PASSWORD, "openid")), anna)).isEqualTo(10000L);
                }
                case "Anna changes her password" -> {
                    String email = newEmail("anna");
                    String anna = openFundedAccount(email);
                    changePassword(email, "another-horse-battery-2");
                    assertThat(balance(tokenFor(signIn(email, "another-horse-battery-2", "openid")), anna)).isEqualTo(10000L);
                }
                case "`transfers-service` gets a new password of its own" ->
                    getsTheSameBookingAfter(() -> keycloak.giveNewSecretTo(TRANSFERS_SERVICE));
                case "the identity provider is set up again from nothing" ->
                    getsTheSameBookingAfter(keycloak::setUpAgainFromNothing);
                case "the same, and a bank officer sends Anna's first money again" -> getsTheFirstMoneyOnce();
                default -> throw new IllegalArgumentException(change);
            }
        }

        @Test
        @DisplayName("Counter-example: The one where Anna gives up anna@example.com and someone else registers with it. That is a new "
                + "customer, who sees none of Anna's accounts.")
        void doesNotTakeANewCustomerForTheOneWhoHadTheEmail() {
            String email = newEmail("anna");
            String anna = openFundedAccount(email);
            changeEmail(email, newEmail("anna-new"));

            register(email);

            String someoneElse = tokenFor(signIn(email, PASSWORD, "openid"));
            MvcTestResult annasAccount = requestAccount(someoneElse, anna);
            assertThat(annasAccount).hasStatus(404);
            assertThat(body(annasAccount).path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");
        }

        // Not an example but the decision under this rule: a demo needs customers whose accounts are still theirs afterwards.
        @ParameterizedTest(name = "Decided (Q5, 2026-12-26): the prepared demo customers keep their fixed ids: {0}")
        @ValueSource(strings = { "anna.demo@example.com", "john.demo@example.com" })
        void keepsTheIdsOfTheDemoCustomers(String email) {
            String account = openEurAccount(tokenFor(signIn(email, DEMO_PASSWORD, "openid"))).required("id").asString();

            keycloak.setUpAgainFromNothing();

            assertThat(balance(tokenFor(signIn(email, DEMO_PASSWORD, "openid")), account)).isEqualTo(0L);
        }

        /** T1 is booked before the change and sent again after it: the same entry, and FEE got its 0.50 EUR once. */
        private void getsTheSameBookingAfter(Runnable change) {
            String anna = openFundedAccount(newEmail("anna"));
            String johnsEmail = newEmail("john");
            register(johnsEmail);
            String john = openEurAccount(tokenFor(signIn(johnsEmail, PASSWORD, "openid"))).required("id").asString();
            String fee = internalAccount("FEE");
            long feeBefore = internalBalance(fee);
            String t1 = UUID.randomUUID().toString();
            String postings = """
                    {"kind": "TRANSFER", "postings": [
                      {"accountId": "%s", "amountMinor": -5050, "currency": "EUR"},
                      {"accountId": "%s", "amountMinor": 5000, "currency": "EUR"},
                      {"accountId": "%s", "amountMinor": 50, "currency": "EUR"}]}""".formatted(anna, john, fee);
            MvcTestResult e1 = book(transfersServiceToken(), t1, postings);
            assertThat(e1).hasStatus(201);
            assertThat(body(e1).required("postings")).hasSize(3);
            assertPosting(e1, anna, -5050L, 4950L);
            assertPosting(e1, john, 5000L, 5000L);
            assertPosting(e1, fee, 50L, feeBefore + 50L);

            change.run();

            MvcTestResult again = book(transfersServiceToken(), t1, postings);
            assertThat(again).hasStatus(201).hasHeader("Idempotent-Replayed", "true");
            assertThat(body(again)).isEqualTo(body(e1));
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(50L);
        }

        /** For the demo customer Anna, who can still sign in after a setup from nothing (Q5) and see what she has. */
        private void getsTheFirstMoneyOnce() {
            String annasEmail = "anna.demo@example.com";
            String anna = openEurAccount(tokenFor(signIn(annasEmail, DEMO_PASSWORD, "openid"))).required("id").asString();
            String settlement = internalAccount("SETTLEMENT");
            long settlementBefore = internalBalance(settlement);
            String requestId = UUID.randomUUID().toString();
            MvcTestResult first = book(officerToken(), requestId, firstMoney(settlement, anna));
            assertThat(first).hasStatus(201);
            assertThat(body(first).required("postings")).hasSize(2);
            assertPosting(first, settlement, -10000L, settlementBefore - 10000L);
            assertPosting(first, anna, 10000L, 10000L);

            keycloak.setUpAgainFromNothing();

            MvcTestResult again = book(officerToken(), requestId, firstMoney(settlement, anna));
            assertThat(again).hasStatus(201).hasHeader("Idempotent-Replayed", "true");
            assertThat(body(again)).isEqualTo(body(first));
            assertThat(balance(tokenFor(signIn(annasEmail, DEMO_PASSWORD, "openid")), anna)).isEqualTo(10000L);
            assertThat(internalBalance(settlement) - settlementBefore).isEqualTo(-10000L);
        }

        private void changeEmail(String email, String newEmail) {
            Page changed = changeOnItsPage("UPDATE_PROFILE", email, "Email", Map.of("email", newEmail));
            assertThat(changed.isBackAtTheBank()).as("changed the email: %s", changed.text()).isTrue();
        }

        private void changePassword(String email, String newPassword) {
            Page changed = changeOnItsPage("UPDATE_PASSWORD", email, "New Password",
                    Map.of("password-new", newPassword, "password-confirm", newPassword));
            assertThat(changed.isBackAtTheBank()).as("changed the password: %s", changed.text()).isTrue();
        }

        /** The identity provider's own page for a change, which a customer reaches by signing in. */
        private Page changeOnItsPage(String action, String email, String field, Map<String, String> values) {
            Browser browser = new Browser();
            URI address = UriComponentsBuilder.fromUri(signInAddress(WEB_UI, "openid", "login")).queryParam("kc_action", action)
                    .build(true).toUri();
            Page form = browser.submit(browser.open(address), Map.of("username", email, "password", PASSWORD));
            assertThat(form.text()).as("the page for the change").contains(field);
            return browser.submit(form, values);
        }

    }

    /** The gateway's part of this rule is tested in {@code api-gateway}. */
    @Nested
    @DisplayName("Rule 3: Must stop a request without a valid sign-in at the gateway")
    class Rule3 {

        // Anna signs in to both, so the tokens differ only in the application they are meant for.
        @Test
        @DisplayName("The one where a token meant for another application reaches `ledger-service` directly, past the gateway. It is "
                + "refused as not signed in there too.")
        void refusesATokenMeantForAnotherApplication() {
            String anna = newEmail("anna");
            register(anna);
            String account = openEurAccount(tokenFor(signIn(anna, PASSWORD, "openid"))).required("id").asString();
            String application = "another-application-" + UUID.randomUUID();
            keycloak.addApplication(application, WEB_UI_ADDRESS);

            String token = tokenFor(application, signIn(application, anna, PASSWORD, "openid"));

            MvcTestResult refused = requestAccount(token, account);
            assertThat(refused).hasStatus(401);
            assertThat(body(refused).path("code").asString()).isEqualTo("UNAUTHENTICATED");
        }

    }

    /** The gateway's part of this rule is tested in {@code api-gateway}. */
    @Nested
    @DisplayName("Rule 4: Must decide who is asking from the sign-in alone")
    class Rule4 {

        // No request has a place for a customer id, so John tries the usual ones: the address and a header.
        @Test
        @DisplayName("Counter-example: The one where John is signed in and adds Anna's customer id to his request. It is ignored: he "
                + "is John, and Anna's account is \"account not found\".")
        void ignoresACustomerIdInTheRequest() {
            String annasEmail = newEmail("anna");
            String annasAccount = openFundedAccount(annasEmail);
            String annasId = customerId(tokenFor(signIn(annasEmail, PASSWORD, "openid")));
            String johnsEmail = newEmail("john");
            register(johnsEmail);
            String john = tokenFor(signIn(johnsEmail, PASSWORD, "openid"));
            String johnsAccount = openEurAccount(john).required("id").asString();

            MvcTestResult annas = requestAccountAs(annasId, john, annasAccount);
            MvcTestResult johns = requestAccountAs(annasId, john, johnsAccount);

            assertThat(annas).hasStatus(404);
            assertThat(body(annas).path("code").asString()).isEqualTo("ACCOUNT_NOT_FOUND");
            assertThat(johns).hasStatus(200);
            assertThat(body(johns).required("id").asString()).isEqualTo(johnsAccount);
        }

        private MvcTestResult requestAccountAs(String customerId, String token, String accountId) {
            return mvc.get().uri("/api/v1/accounts/{id}?customerId={customerId}", accountId, customerId)
                    .header("X-Customer-Id", customerId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange();
        }

        private String customerId(String token) {
            return json.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1])).required("sub").asString();
        }

    }

    @Nested
    @DisplayName("Rule 5: Must give each kind of identity only its own permissions")
    class Rule5 {

        // Transfers are sent and reversed at transfers-service, which is not built yet, so for them only the permission is checked.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # identity          | may
                customer            | read and change their own accounts, read and send their own transfers
                bank officer        | book the first money, and ask for a reversal
                `transfers-service` | book and reverse in the ledger
                """)
        void hasItsOwnPermissionsAndNoOthers(String identity, String may) {
            switch (identity) {
                case "customer" -> readsAndChangesTheirOwnAccounts();
                case "bank officer" -> booksTheFirstMoney();
                case "`transfers-service`" -> booksAndReverses();
                default -> throw new IllegalArgumentException(identity);
            }
        }

        @ParameterizedTest(name = "{0}, {1}: {2}")
        @CsvSource(delimiter = '|', quoteCharacter = '\'', textBlock = """
                # who asks                                | for what                                       | outcome
                Anna                                      | to open an account                             | opened
                Anna, signed in with read-only permission | to open an account                             | refused: "missing permission"; no account is created
                a bank officer                            | to open an account                             | refused: "missing permission"; no account is created
                `transfers-service`, as itself            | to open an account                             | refused; no account is created
                Anna                                      | to book in the ledger, from inside the network | refused: "missing permission"; nothing booked
                """)
        void refusesWhatIsNotTheirs(String who, String what, String outcome) {
            String key = UUID.randomUUID().toString();
            switch (who + ", " + what) {
                case "Anna, to open an account" -> assertThat(requestEurAccount(customerToken("anna"), key)).hasStatus(201);
                case "Anna, signed in with read-only permission, to open an account" -> refusesAReadOnlySignInToOpenAnAccount(key);
                case "a bank officer, to open an account" ->
                    assertRefused(requestEurAccount(officerToken(), key), 403, "MISSING_PERMISSION");
                // It is not a customer at all: its token names a service.
                case "`transfers-service`, as itself, to open an account" ->
                    assertRefused(requestEurAccount(transfersServiceToken(), key), 401, "UNAUTHENTICATED");
                case "Anna, to book in the ledger, from inside the network" -> refusesACustomerWhoBooks(key);
                default -> throw new IllegalArgumentException(who + ", " + what);
            }
        }

        @Test
        @DisplayName("The one where the bank gives Anna's own sign-in the officer's role by mistake. She cannot put the first money on "
                + "her account: refused as \"missing permission\", and nothing is booked. She still sees her account.")
        void refusesFirstMoneyFromACustomerWithTheOfficersRole() {
            String email = newEmail("anna");
            register(email);
            keycloak.giveOfficersRoleTo(email);
            String anna = tokenFor(signIn(email, PASSWORD, "openid"));
            assertThat(permissions(anna)).contains("ledger:admin", "accounts:write");
            String account = openEurAccount(anna).required("id").asString();
            String settlement = internalAccount("SETTLEMENT");
            long settlementBefore = internalBalance(settlement);

            assertRefused(book(anna, UUID.randomUUID().toString(), firstMoney(settlement, account)), 403, "MISSING_PERMISSION");

            assertThat(balance(anna, account)).isEqualTo(0L);
            assertThat(internalBalance(settlement) - settlementBefore).isEqualTo(0L);
        }

        // The officer's sign-in has no permission to read accounts (Q7), so it does not matter whose account it is.
        @Test
        @DisplayName("Counter-example: The one where a bank officer is also a customer. They have two sign-ins, and see their own "
                + "account only with the customer's.")
        void showsAnOfficersOwnAccountOnlyToTheCustomer() {
            String asCustomer = customerToken("officer-as-customer");
            String account = openEurAccount(asCustomer).required("id").asString();

            assertRefused(requestAccount(officerToken(), account), 403, "MISSING_PERMISSION");
            assertThat(balance(asCustomer, account)).isEqualTo(0L);
        }

        private void readsAndChangesTheirOwnAccounts() {
            String customer = customerToken("anna");
            assertThat(permissions(customer)).containsExactlyInAnyOrder("accounts:read", "accounts:write",
                    "transfers:read", "transfers:write");
            String account = openEurAccount(customer).required("id").asString();
            MvcTestResult history = mvc.get().uri("/api/v1/accounts/{id}/postings", account)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer).exchange();
            assertThat(history).hasStatus(200);
            assertThat(body(history).required("items")).isEmpty();
            MvcTestResult closed = mvc.post().uri("/api/v1/accounts/{id}/close", account)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).exchange();
            assertThat(closed).hasStatus(200);
            assertThat(body(closed).required("status").asString()).isEqualTo("CLOSED");
        }

        private void booksTheFirstMoney() {
            String officer = officerToken();
            assertThat(permissions(officer)).containsExactly("ledger:admin");
            String customer = customerToken("anna");
            String account = openEurAccount(customer).required("id").asString();
            String settlement = internalAccount("SETTLEMENT");
            long settlementBefore = internalBalance(settlement);

            MvcTestResult entry = book(officer, UUID.randomUUID().toString(), firstMoney(settlement, account));

            assertThat(entry).hasStatus(201);
            assertThat(body(entry).required("postings")).hasSize(2);
            assertPosting(entry, settlement, -10000L, settlementBefore - 10000L);
            assertPosting(entry, account, 10000L, 10000L);
            assertThat(balance(customer, account)).isEqualTo(10000L);
        }

        private void booksAndReverses() {
            String service = transfersServiceToken();
            assertThat(permissions(service)).containsExactly("ledger:book");
            String annas = openFundedAccount(newEmail("anna"));
            String johns = openEurAccount(customerToken("john")).required("id").asString();
            String fee = internalAccount("FEE");
            long feeBefore = internalBalance(fee);
            String transferId = UUID.randomUUID().toString();

            MvcTestResult booking = book(service, transferId, transfer(annas, johns, fee));
            MvcTestResult reversal = mvc.post().uri("/internal/reversals")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                    .header("Idempotency-Key", transferId).exchange();

            assertThat(booking).hasStatus(201);
            assertThat(body(booking).required("postings")).hasSize(3);
            assertPosting(booking, annas, -5050L, 4950L);
            assertPosting(booking, johns, 5000L, 5000L);
            assertPosting(booking, fee, 50L, feeBefore + 50L);
            assertThat(reversal).hasStatus(201);
            assertThat(body(reversal).required("postings")).hasSize(3);
            assertPosting(reversal, annas, 5050L, 10000L);
            assertPosting(reversal, johns, -5000L, 0L);
            assertPosting(reversal, fee, -50L, feeBefore);
        }

        private void refusesAReadOnlySignInToOpenAnAccount(String key) {
            String email = newEmail("anna");
            register(email);
            String viewer = "statement-viewer-" + UUID.randomUUID();
            keycloak.addReadOnlyApplication(viewer, WEB_UI_ADDRESS);
            String readOnly = tokenFor(viewer, signIn(viewer, email, PASSWORD, "openid"));
            assertThat(permissions(readOnly)).containsExactly("accounts:read");

            assertRefused(requestEurAccount(readOnly, key), 403, "MISSING_PERMISSION");

            // The same request with all her permissions is not a repeat, so the refused one created nothing.
            MvcTestResult opened = requestEurAccount(tokenFor(signIn(email, PASSWORD, "openid")), key);
            assertThat(opened).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        }

        private void refusesACustomerWhoBooks(String key) {
            String email = newEmail("anna");
            String annas = openFundedAccount(email);
            String anna = tokenFor(signIn(email, PASSWORD, "openid"));
            String john = customerToken("john");
            String johns = openEurAccount(john).required("id").asString();
            String fee = internalAccount("FEE");
            long feeBefore = internalBalance(fee);
            assertThat(permissionsWhenAskingFor("ledger:book", email)).doesNotContain("ledger:book");

            assertRefused(book(anna, key, transfer(annas, johns, fee)), 403, "MISSING_PERMISSION");

            assertThat(balance(anna, annas)).isEqualTo(10000L);
            assertThat(balance(john, johns)).isEqualTo(0L);
            assertThat(internalBalance(fee) - feeBefore).isEqualTo(0L);
        }

        /** Registers a new customer and signs them in. */
        private String customerToken(String name) {
            String email = newEmail(name);
            register(email);
            return tokenFor(signIn(email, PASSWORD, "openid"));
        }

        /** 50.00 EUR with a fee of 0.50 EUR. */
        private String transfer(String from, String to, String fee) {
            return """
                    {"kind": "TRANSFER", "postings": [
                      {"accountId": "%s", "amountMinor": -5050, "currency": "EUR"},
                      {"accountId": "%s", "amountMinor": 5000, "currency": "EUR"},
                      {"accountId": "%s", "amountMinor": 50, "currency": "EUR"}]}""".formatted(from, to, fee);
        }

        private void assertRefused(MvcTestResult response, int status, String code) {
            assertThat(response).hasStatus(status);
            assertThat(body(response).path("code").asString()).isEqualTo(code);
            assertThat(body(response).has("id")).isFalse();
            assertThat(response).doesNotContainHeader(HttpHeaders.LOCATION);
        }

    }

    /**
     * Registers a customer whose EUR account holds 100.00 EUR. Only a bank officer can put the first money there.
     */
    private String openFundedAccount(String email) {
        register(email);
        String accountId = openEurAccount(tokenFor(signIn(email, PASSWORD, "openid"))).required("id").asString();
        String booking = firstMoney(internalAccount("SETTLEMENT"), accountId);
        assertThat(book(officerToken(), UUID.randomUUID().toString(), booking)).hasStatus(201);
        return accountId;
    }

    /** 100.00 EUR from SETTLEMENT, which only a bank officer may book. */
    private static String firstMoney(String settlement, String account) {
        return """
                {"kind": "FIRST_MONEY", "postings": [
                  {"accountId": "%s", "amountMinor": -10000, "currency": "EUR"},
                  {"accountId": "%s", "amountMinor": 10000, "currency": "EUR"}]}""".formatted(settlement, account);
    }

    private String officerToken() {
        return tokenFor(signIn(OFFICER, DEMO_PASSWORD, "openid"));
    }

    private String transfersServiceToken() {
        return tokenOfItsOwn(TRANSFERS_SERVICE, keycloak.secretOf(TRANSFERS_SERVICE));
    }

    /** Signs in without a customer or a browser, as a service does. */
    private String tokenOfItsOwn(String name, String secret) {
        return token(Map.of("grant_type", "client_credentials", "client_id", name, "client_secret", secret));
    }

    private MvcTestResult book(String token, String requestId, String booking) {
        return mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", requestId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(booking)
                .exchange();
    }

    private void assertPosting(MvcTestResult entry, String accountId, long amountMinor, long balanceAfterMinor) {
        JsonNode posting = body(entry).required("postings").valueStream()
                .filter(candidate -> candidate.required("accountId").asString().equals(accountId))
                .findFirst().orElseThrow();
        assertThat(posting.required("amountMinor").longValue()).isEqualTo(amountMinor);
        assertThat(posting.required("currency").asString()).isEqualTo("EUR");
        assertThat(posting.required("balanceAfterMinor").longValue()).isEqualTo(balanceAfterMinor);
    }

    /** The bank's own accounts, which only a service can read. */
    private String internalAccount(String kind) {
        MvcTestResult response = mvc.get().uri("/internal/accounts?kind={kind}&currency=EUR", kind)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + transfersServiceToken()).exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("items").required(0).required("id").asString();
    }

    private long internalBalance(String accountId) {
        MvcTestResult response = mvc.get().uri("/internal/accounts/{id}", accountId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + transfersServiceToken()).exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
    }

    private long balance(String token, String accountId) {
        return getAccount(token, accountId).required("ledgerBalanceMinor").longValue();
    }

    /** Tests share one identity provider, so each registers people of its own. */
    private static String newEmail(String name) {
        return name + "-" + UUID.randomUUID() + "@example.com";
    }

    private void register(String email) {
        Page registered = register(email, PASSWORD);
        assertThat(registered.isBackAtTheBank()).as("registered: %s", registered.text()).isTrue();
    }

    /**
     * Registers with nothing but an email and a password, on the identity provider's own page. Ends back at the bank, or on
     * the page that says why not.
     */
    private Page register(String email, String password) {
        Browser browser = new Browser();
        Page form = browser.open(signInAddress(WEB_UI, "openid", "create"));
        assertThat(form.status()).as("the registration page of the identity provider").isEqualTo(200);
        return browser.submit(form, Map.of("email", email, "password", password, "password-confirm", password));
    }

    /** Signs in with a new browser. Ends back at the bank, or on the page that says why not. */
    private Page signIn(String email, String password, String scope) {
        return signIn(WEB_UI, email, password, scope);
    }

    private Page signIn(String application, String email, String password, String scope) {
        Browser browser = new Browser();
        Page form = browser.open(signInAddress(application, scope, "login"));
        if (form.isBackAtTheBank()) {
            return form;
        }
        assertThat(form.status()).as("the sign-in page of the identity provider").isEqualTo(200);
        return browser.submit(form, Map.of("username", email, "password", password));
    }

    /** The permissions of a sign-in that asks for {@code scope} as well: none if the identity provider refuses to ask. */
    private Set<String> permissionsWhenAskingFor(String scope, String email) {
        Page signedIn = signIn(email, PASSWORD, "openid " + scope);
        if (signedIn.parameter("error") != null) {
            assertThat(signedIn.parameter("error")).isEqualTo("invalid_scope");
            return Set.of();
        }
        return permissions(tokenFor(signedIn));
    }

    /** What the token lets its owner do. {@code openid} only says that it comes from a sign-in. */
    private Set<String> permissions(String token) {
        String claims = token.split("\\.")[1];
        return Stream.of(json.readTree(Base64.getUrlDecoder().decode(claims)).path("scope").asString("").split(" "))
                .filter(permission -> !permission.isEmpty() && !permission.equals("openid"))
                .collect(Collectors.toSet());
    }

    /** One verifier for all sign-ins is enough here: it protects a real browser's code from other apps (PKCE). */
    private static final String CODE_VERIFIER = "a-code-verifier-of-at-least-forty-three-characters";

    private URI signInAddress(String application, String scope, String prompt) {
        return UriComponentsBuilder.fromUriString(keycloak.realmUrl() + "/protocol/openid-connect/auth")
                .queryParam("client_id", application)
                .queryParam("response_type", "code")
                .queryParam("redirect_uri", WEB_UI_ADDRESS)
                .queryParam("scope", scope)
                .queryParam("prompt", prompt)
                .queryParam("code_challenge_method", "S256")
                .queryParam("code_challenge", sha256(CODE_VERIFIER))
                .encode().build().toUri();
    }

    /** What the UI does once the customer is back: it exchanges the code in its address for a token. */
    private String tokenFor(Page signedIn) {
        return tokenFor(WEB_UI, signedIn);
    }

    private String tokenFor(String application, Page signedIn) {
        assertThat(signedIn.isBackAtTheBank()).as("signed in: %s", signedIn.text()).isTrue();
        assertThat(signedIn.parameter("code")).as("the code in %s", signedIn.address()).isNotBlank();
        return token(Map.of("grant_type", "authorization_code", "client_id", application, "redirect_uri", WEB_UI_ADDRESS,
                "code", signedIn.parameter("code"), "code_verifier", CODE_VERIFIER));
    }

    private String token(Map<String, String> request) {
        HttpResponse<String> response = Browser.send(HttpRequest
                .newBuilder(URI.create(keycloak.realmUrl() + "/protocol/openid-connect/token"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE).POST(form(request)));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readTree(response.body()).required("access_token").asString();
    }

    private JsonNode openEurAccount(String token) {
        MvcTestResult opened = requestEurAccount(token, UUID.randomUUID().toString());
        assertThat(opened).hasStatus(201);
        return getAccount(token, body(opened).required("id").asString());
    }

    private MvcTestResult requestEurAccount(String token, String idempotencyKey) {
        return mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"currency": "EUR"}""")
                .exchange();
    }

    private JsonNode getAccount(String token, String accountId) {
        MvcTestResult response = requestAccount(token, accountId);
        assertThat(response).hasStatus(200);
        return body(response);
    }

    private MvcTestResult requestAccount(String token, String accountId) {
        return mvc.get().uri("/api/v1/accounts/{id}", accountId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

    private static HttpRequest.BodyPublisher form(Map<String, String> fields) {
        return HttpRequest.BodyPublishers.ofString(fields.entrySet().stream()
                .map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&")));
    }

    private static String sha256(String text) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** What the browser shows. Once the customer is back at the bank, only the address counts: no UI runs in these tests. */
    private record Page(URI address, int status, String html) {

        private static final Pattern FORM_ACTION = Pattern.compile("<form[^>]*\\saction=\"([^\"]+)\"");

        boolean isBackAtTheBank() {
            return address.toString().startsWith(WEB_UI_ADDRESS);
        }

        /** The value in the address, or null. */
        String parameter(String name) {
            return UriComponentsBuilder.fromUri(address).build().getQueryParams().getFirst(name);
        }

        URI formAction() {
            Matcher form = FORM_ACTION.matcher(html);
            assertThat(form.find()).as("a form on the page: %s", text()).isTrue();
            return URI.create(HtmlUtils.htmlUnescape(form.group(1)));
        }

        /** What a person reads on the page. */
        String text() {
            String withoutTags = html.replaceAll("(?is)<(script|style).*?</\\1>", " ").replaceAll("(?s)<[^>]*>", " ");
            return HtmlUtils.htmlUnescape(withoutTags).replaceAll("\\s+", " ").trim();
        }

    }

    /**
     * Keeps cookies and follows redirects, but not to the bank. The JDK's own cookie store would not send the identity
     * provider's secure cookies back over plain HTTP, as browsers do on localhost.
     */
    private static final class Browser {

        private final Map<String, String> cookies = new LinkedHashMap<>();

        Page open(URI address) {
            return follow(address, request(address).GET());
        }

        /** The password goes only where the form was: to the identity provider, never to the bank (Q3). */
        Page submit(Page page, Map<String, String> fields) {
            URI action = page.formAction();
            assertThat(action.getAuthority()).as("where the form is sent").isEqualTo(page.address().getAuthority());
            return follow(action, request(action)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE).POST(form(fields)));
        }

        private Page follow(URI address, HttpRequest.Builder request) {
            HttpResponse<String> response = send(request);
            response.headers().allValues(HttpHeaders.SET_COOKIE).forEach(cookie -> {
                String[] nameAndValue = cookie.split(";", 2)[0].split("=", 2);
                cookies.put(nameAndValue[0], nameAndValue[1]);
            });
            if (response.statusCode() / 100 != 3) {
                return new Page(address, response.statusCode(), response.body());
            }
            URI next = address.resolve(response.headers().firstValue(HttpHeaders.LOCATION).orElseThrow());
            Page bank = new Page(next, response.statusCode(), "");
            return bank.isBackAtTheBank() ? bank : follow(next, request(next).GET());
        }

        private HttpRequest.Builder request(URI address) {
            HttpRequest.Builder request = HttpRequest.newBuilder(address);
            if (!cookies.isEmpty()) {
                request.header(HttpHeaders.COOKIE, cookies.entrySet().stream()
                        .map(cookie -> cookie.getKey() + "=" + cookie.getValue()).collect(Collectors.joining("; ")));
            }
            return request;
        }

        private static HttpResponse<String> send(HttpRequest.Builder request) {
            try (HttpClient client = HttpClient.newHttpClient()) {
                return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            }
            catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }

    }

}
