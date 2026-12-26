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

    /** Of the customers that the setup prepares. */
    private static final String DEMO_PASSWORD = "demo-password-for-local-use";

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
    @DisplayName("Rule 2: Must know each customer and each service by an id that never changes")
    class Rule2 {

        // T1 is Anna −50.50, John +50.00, FEE +0.50. After a setup from nothing nobody who registered can sign in (Q5), so FEE
        // tells whether T1 was booked twice.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # what changes                                     | outcome
                Anna changes her email                             | the same customer; she still sees her account with 100.00 EUR
                Anna changes her password                          | the same customer
                `transfers-service` gets a new password of its own | the same service; T1 sent again gets the booking it already has
                the identity provider is set up again from nothing | `transfers-service` is still the same service; T1 sent again gets the booking it already has
                """)
        void keepsTheIdWhateverElseChanges(String change, String outcome) {
            String email = newEmail("anna");
            String anna = openFundedAccount(email);
            switch (change) {
                case "Anna changes her email" -> {
                    String newEmail = newEmail("anna-new");
                    changeEmail(email, newEmail);
                    assertThat(balance(tokenFor(signIn(newEmail, PASSWORD, "openid")), anna)).isEqualTo(10000L);
                }
                case "Anna changes her password" -> {
                    changePassword(email, "another-horse-battery-2");
                    assertThat(balance(tokenFor(signIn(email, "another-horse-battery-2", "openid")), anna)).isEqualTo(10000L);
                }
                case "`transfers-service` gets a new password of its own" ->
                    getsTheSameBookingAfter(() -> keycloak.giveNewSecretTo(TRANSFERS_SERVICE), anna);
                case "the identity provider is set up again from nothing" ->
                    getsTheSameBookingAfter(keycloak::setUpAgainFromNothing, anna);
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
        private void getsTheSameBookingAfter(Runnable change, String anna) {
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

        private void assertPosting(MvcTestResult entry, String accountId, long amountMinor, long balanceAfterMinor) {
            JsonNode posting = body(entry).required("postings").valueStream()
                    .filter(candidate -> candidate.required("accountId").asString().equals(accountId))
                    .findFirst().orElseThrow();
            assertThat(posting.required("amountMinor").longValue()).isEqualTo(amountMinor);
            assertThat(posting.required("currency").asString()).isEqualTo("EUR");
            assertThat(posting.required("balanceAfterMinor").longValue()).isEqualTo(balanceAfterMinor);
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
            URI address = UriComponentsBuilder.fromUri(signInAddress("openid", "login")).queryParam("kc_action", action)
                    .build(true).toUri();
            Page form = browser.submit(browser.open(address), Map.of("username", email, "password", PASSWORD));
            assertThat(form.text()).as("the page for the change").contains(field);
            return browser.submit(form, values);
        }

    }

    /**
     * Registers a customer whose EUR account holds 100.00 EUR. Only a bank officer can put the first money there; until the
     * setup has one (Rule 5), the test acts as the bank and adds one.
     */
    private String openFundedAccount(String email) {
        register(email);
        String accountId = openEurAccount(tokenFor(signIn(email, PASSWORD, "openid"))).required("id").asString();
        String settlement = internalAccount("SETTLEMENT");
        String officer = "officer-" + UUID.randomUUID();
        keycloak.addIdentity(officer, "officers-secret", "ledger:admin");
        assertThat(book(tokenOfItsOwn(officer, "officers-secret"), UUID.randomUUID().toString(), """
                {"kind": "FIRST_MONEY", "postings": [
                  {"accountId": "%s", "amountMinor": -10000, "currency": "EUR"},
                  {"accountId": "%s", "amountMinor": 10000, "currency": "EUR"}]}""".formatted(settlement, accountId)))
                .hasStatus(201);
        return accountId;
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
        Page form = browser.open(signInAddress("openid", "create"));
        assertThat(form.status()).as("the registration page of the identity provider").isEqualTo(200);
        return browser.submit(form, Map.of("email", email, "password", password, "password-confirm", password));
    }

    /** Signs in with a new browser. Ends back at the bank, or on the page that says why not. */
    private Page signIn(String email, String password, String scope) {
        Browser browser = new Browser();
        Page form = browser.open(signInAddress(scope, "login"));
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
        String claims = tokenFor(signedIn).split("\\.")[1];
        return Set.of(json.readTree(Base64.getUrlDecoder().decode(claims)).required("scope").asString().split(" "));
    }

    /** One verifier for all sign-ins is enough here: it protects a real browser's code from other apps (PKCE). */
    private static final String CODE_VERIFIER = "a-code-verifier-of-at-least-forty-three-characters";

    private URI signInAddress(String scope, String prompt) {
        return UriComponentsBuilder.fromUriString(keycloak.realmUrl() + "/protocol/openid-connect/auth")
                .queryParam("client_id", WEB_UI)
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
        assertThat(signedIn.isBackAtTheBank()).as("signed in: %s", signedIn.text()).isTrue();
        assertThat(signedIn.parameter("code")).as("the code in %s", signedIn.address()).isNotBlank();
        return token(Map.of("grant_type", "authorization_code", "client_id", WEB_UI, "redirect_uri", WEB_UI_ADDRESS,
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
        MvcTestResult opened = mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"currency": "EUR"}""")
                .exchange();
        assertThat(opened).hasStatus(201);
        return getAccount(token, body(opened).required("id").asString());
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
