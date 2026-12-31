package io.github.alexandervoyuev.ledgerpayments.gateway.acceptance;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.alexandervoyuev.ledgerpayments.gateway.ApiGatewayApplication;
import io.github.alexandervoyuev.ledgerpayments.gateway.KeycloakTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.gateway.KeycloakTestcontainersConfiguration.KeycloakContainer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Acceptance tests for the gateway's part of {@code docs/specs/sign-in.md}. The tokens come from a real identity provider;
 * WireMock stands in for the services behind the gateway, and shows whether they were asked.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(KeycloakTestcontainersConfiguration.class)
class SignInIT {

    /** Both services behind the gateway. Like them, it speaks HTTP/1.1 only. */
    private static final WireMockServer SERVICES = new WireMockServer(
            options().bindAddress("127.0.0.1").dynamicPort().http2PlainDisabled(true));

    static {
        SERVICES.start();
    }

    private static final String WEB_UI = "web-ui";

    private static final String WEB_UI_ADDRESS = "http://localhost:5173/";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final KeycloakContainer keycloak;

    SignInIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired KeycloakContainer keycloak) {
        this.mvc = mvc;
        this.json = json;
        this.keycloak = keycloak;
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry properties) {
        properties.add("gateway.ledger-service-url", SERVICES::baseUrl);
        properties.add("gateway.transfers-service-url", SERVICES::baseUrl);
    }

    @BeforeEach
    void forgetEarlierRequests() {
        SERVICES.resetAll();
    }

    @AfterAll
    static void stopServices() {
        SERVICES.stop();
    }

    @Nested
    @DisplayName("Rule 3: Must stop a request without a valid sign-in at the gateway")
    class Rule3 {

        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # token of the request                                              | outcome
                Anna's, valid                                                       | passed on to the service
                none                                                                | refused as not signed in; no service is asked
                expired                                                             | refused as not signed in; no service is asked
                changed after it was signed, or signed by someone else              | refused as not signed in; no service is asked
                signed by our identity provider, but meant for another application  | refused as not signed in; no service is asked
                """)
        void letsOnlyAValidSignInThrough(String token, String outcome) {
            switch (token) {
                case "Anna's, valid" -> assertPassedOn(annasToken(WEB_UI, WEB_UI_ADDRESS));
                case "none" -> assertRefusedAsNotSignedIn(null);
                case "expired" -> {
                    // Anna's own token, signed again with a key that the identity provider publishes: only the time differs.
                    KeyPair key = newKey();
                    String keyId = keycloak.publish(key);
                    JsonNode claims = claims(annasToken(WEB_UI, WEB_UI_ADDRESS));
                    Instant now = Instant.now();
                    assertPassedOn(sign(claims, now, now.plusSeconds(300), keyId, key));
                    assertRefusedAsNotSignedIn(sign(claims, now.minusSeconds(7200), now.minusSeconds(3600), keyId, key));
                }
                case "changed after it was signed, or signed by someone else" -> {
                    String annas = annasToken(WEB_UI, WEB_UI_ADDRESS);
                    String[] parts = annas.split("\\.");
                    ObjectNode johns = ((ObjectNode) claims(annas)).put("sub", UUID.randomUUID().toString());
                    assertRefusedAsNotSignedIn(parts[0] + "." + base64(json.writeValueAsBytes(johns)) + "." + parts[2]);

                    String keyId = json.readTree(Base64.getUrlDecoder().decode(parts[0])).required("kid").asString();
                    Instant now = Instant.now();
                    assertRefusedAsNotSignedIn(sign(claims(annas), now, now.plusSeconds(300), keyId, newKey()));
                }
                case "signed by our identity provider, but meant for another application" -> {
                    String application = "another-application-" + UUID.randomUUID();
                    keycloak.addApplication(application, "http://localhost:9999/");
                    assertRefusedAsNotSignedIn(annasToken(application, "http://localhost:9999/"));
                }
                default -> throw new IllegalArgumentException(token);
            }
        }

        @Test
        @DisplayName("The one where the identity provider starts to sign with a new key. Anna's new token is accepted, and nobody "
                + "restarts anything.")
        void acceptsATokenSignedWithANewKey() {
            String before = annasToken(WEB_UI, WEB_UI_ADDRESS);
            assertPassedOn(before);

            keycloak.startSigningWithANewKey();

            String after = annasToken(WEB_UI, WEB_UI_ADDRESS);
            assertThat(after.split("\\.")[0]).as("the header, which names the key").isNotEqualTo(before.split("\\.")[0]);
            assertPassedOn(after);
        }

        @Test
        @DisplayName("Counter-example: The one where the operator asks the gateway whether it is running. It answers without a "
                + "sign-in, and tells nothing about customers.")
        void tellsTheOperatorThatItIsRunning() {
            MvcTestResult health = mvc.get().uri("/actuator/health").exchange();

            assertThat(health).hasStatus(200);
            JsonNode answer = body(health);
            assertThat(answer.required("status").asString()).isEqualTo("UP");
            // The groups are the names of further health checks, nothing more.
            assertThat(answer.propertyNames()).isSubsetOf("status", "groups");
        }

        @ParameterizedTest(name = "Counter-example: The one where someone asks the gateway for an internal command, with or without a "
                + "valid sign-in. There is no such address. ({0})")
        @CsvSource({ "with", "without" })
        void hasNoAddressForAnInternalCommand(String validSignIn) {
            String booking = """
                    {"kind": "TRANSFER", "postings": []}""";
            var request = mvc.post().uri("/internal/bookings").contentType(MediaType.APPLICATION_JSON).content(booking);
            if (validSignIn.equals("with")) {
                request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + annasToken(WEB_UI, WEB_UI_ADDRESS));
            }

            assertThat(request.exchange()).hasStatus(404);
            SERVICES.verify(0, anyRequestedFor(anyUrl()));
        }

    }

    @Nested
    @DisplayName("Rule 4: Must decide who is asking from the sign-in alone")
    class Rule4 {

        // The ledger's own part, showing Anna the balance that belongs to her sign-in, is tested in ledger-service.
        @Test
        @DisplayName("The one where Anna asks for her account through the gateway. `ledger-service` gets her own sign-in, unchanged, "
                + "and shows 100.00 EUR.")
        void passesAnnasSignInOnUnchanged() {
            String annas = annasToken(WEB_UI, WEB_UI_ADDRESS);
            String account = "/api/v1/accounts/" + UUID.randomUUID();
            SERVICES.stubFor(get(urlEqualTo(account)).willReturn(okJson("""
                    {"currency": "EUR", "ledgerBalanceMinor": 10000, "availableBalanceMinor": 10000}""")));

            MvcTestResult response = ask(account, annas);

            assertThat(response).hasStatus(200);
            assertThat(body(response)).isEqualTo(json.readTree("""
                    {"currency": "EUR", "ledgerBalanceMinor": 10000, "availableBalanceMinor": 10000}"""));
            SERVICES.verify(1, getRequestedFor(urlEqualTo(account))
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + annas)));
        }

    }

    /** The rest of this rule is tested in {@code ledger-service}. */
    @Nested
    @DisplayName("Rule 6: Must end a sign-in after a limited time")
    class Rule6 {

        // A token says itself how long it is valid, so for the gateway a copied token is one like any other: 4 minutes old, and 5 and
        // a half.
        @Test
        @DisplayName("Counter-example: The one where someone copied Anna's token before she signed out. It works until it expires, at "
                + "most 5 minutes later, because services check a token without asking the identity provider.")
        void letsACopiedTokenThroughUntilItExpires() {
            KeyPair key = newKey();
            String keyId = keycloak.publish(key);
            JsonNode claims = claims(annasToken(WEB_UI, WEB_UI_ADDRESS));
            Instant now = Instant.now();

            assertPassedOn(sign(claims, now.minusSeconds(240), now.plusSeconds(60), keyId, key));
            assertRefusedAsNotSignedIn(sign(claims, now.minusSeconds(330), now.minusSeconds(30), keyId, key));
        }

    }

    /** The gateway's part; the rest of this rule is tested in {@code ledger-service}. */
    @Nested
    @DisplayName("Rule 7: Must keep working for signed-in customers while the identity provider is down")
    class Rule7 {

        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # identity provider is down, and ...                         | outcome
                Anna is signed in, and her token is still valid             | served as usual
                the gateway or a service restarts and cannot check any token | it starts; Anna is told to try again later (Q10), and is served once the identity provider is back
                """)
        void keepsWorkingWhileTheIdentityProviderIsDown(String and, String outcome, @TempDir Path directory) {
            String token = annasToken(WEB_UI, WEB_UI_ADDRESS);
            switch (and) {
                case "Anna is signed in, and her token is still valid" -> {
                    assertPassedOn(token);
                    keycloak.whileDown(() -> assertPassedOn(token));
                }
                case "the gateway or a service restarts and cannot check any token" ->
                    isServedByARestartedGatewayOnceItIsBack(token, directory.resolve("copy.log"));
                default -> throw new IllegalArgumentException(and);
            }
        }

        private void isServedByARestartedGatewayOnceItIsBack(String token, Path log) {
            String account = accountThatTheLedgerWouldShow();
            AtomicReference<Process> copy = new AtomicReference<>();
            try {
                keycloak.whileDown(() -> {
                    copy.set(startCopy(log));
                    HttpResponse<String> refused = askCopy(portOf(log), account, token);
                    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(503);
                    assertThat(json.readTree(refused.body()).path("code").asString()).isEqualTo("TEMPORARILY_UNAVAILABLE");
                    SERVICES.verify(0, getRequestedFor(urlEqualTo(account)));
                });

                HttpResponse<String> served = askCopy(portOf(log), account, token);
                assertThat(served.statusCode()).as(served.body()).isEqualTo(200);
                assertThat(json.readTree(served.body()).path("answeredBy").asString()).isEqualTo("ledger-service");
            }
            finally {
                stop(copy.get());
            }
        }

        /**
         * Runs the service as deployed, without the test classes. Where the keys are comes from its own settings, as for bootRun;
         * Docker Compose only names another address for them.
         */
        private Process startCopy(Path log) {
            String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                    .filter(entry -> !entry.contains("classes/java/test") && !entry.contains("resources/test"))
                    .collect(Collectors.joining(File.pathSeparator));
            ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    classpath, ApiGatewayApplication.class.getName(), "--server.port=0",
                    "--gateway.ledger-service-url=" + SERVICES.baseUrl(),
                    "--spring.security.oauth2.resourceserver.jwt.issuer-uri=" + keycloak.realmUrl())
                    .redirectErrorStream(true).redirectOutput(log.toFile());
            Process copy = start(builder);
            await().atMost(Duration.ofSeconds(60)).until(() -> {
                assertThat(copy.isAlive()).as(() -> read(log)).isTrue();
                return read(log).contains("Started ApiGatewayApplication");
            });
            return copy;
        }

        private static Process start(ProcessBuilder builder) {
            try {
                return builder.start();
            }
            catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        private static int portOf(Path log) {
            Matcher started = Pattern.compile("Tomcat started on port (\\d+)").matcher(read(log));
            assertThat(started.find()).isTrue();
            return Integer.parseInt(started.group(1));
        }

        private static String read(Path log) {
            try {
                return Files.readString(log);
            }
            catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        /** What the copy answers to someone with this token. */
        private static HttpResponse<String> askCopy(int port, String path, String token) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).timeout(Duration.ofSeconds(10)).build();
            try (HttpClient client = HttpClient.newHttpClient()) {
                return client.send(request, HttpResponse.BodyHandlers.ofString());
            }
            catch (HttpTimeoutException ex) {
                throw new AssertionError("No answer within 10 seconds to " + path, ex);
            }
            catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }

        private static void stop(Process copy) {
            if (copy != null) {
                copy.destroyForcibly();
            }
        }

    }

    private static String accountThatTheLedgerWouldShow() {
        String account = "/api/v1/accounts/" + UUID.randomUUID();
        SERVICES.stubFor(get(urlEqualTo(account)).willReturn(okJson("""
                {"answeredBy": "ledger-service"}""")));
        return account;
    }

    private void assertPassedOn(String token) {
        String account = accountThatTheLedgerWouldShow();

        MvcTestResult response = ask(account, token);

        assertThat(response).hasStatus(200);
        assertThat(body(response).path("answeredBy").asString()).isEqualTo("ledger-service");
        SERVICES.verify(1, getRequestedFor(urlEqualTo(account)));
    }

    /** The same answer for every reason, and the same as the ledger's own: it does not say which check failed. */
    private void assertRefusedAsNotSignedIn(String token) {
        String account = accountThatTheLedgerWouldShow();

        MvcTestResult response = ask(account, token);

        assertThat(response).hasStatus(401);
        assertThat(response).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(body(response)).isEqualTo(json.readTree("""
                {"title": "Unauthorized", "status": 401, "detail": "Sign in to use this API", "instance": "%s",
                 "code": "UNAUTHENTICATED"}""".formatted(account)));
        assertThat(response).doesNotContainHeader(HttpHeaders.WWW_AUTHENTICATE);
        SERVICES.verify(0, getRequestedFor(urlEqualTo(account)));
    }

    private MvcTestResult ask(String path, String token) {
        var request = mvc.get().uri(path);
        return token == null ? request.exchange()
                : request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

    private JsonNode claims(String token) {
        return json.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
    }

    /** One verifier for all sign-ins is enough here: it protects a real browser's code from other apps (PKCE). */
    private static final String CODE_VERIFIER = "a-code-verifier-of-at-least-forty-three-characters";

    private static final Pattern FORM_ACTION = Pattern.compile("<form[^>]*\\saction=\"([^\"]+)\"");

    /** The demo customer Anna signs in on the identity provider's page, as in a browser, to this application. */
    private String annasToken(String application, String applicationAddress) {
        String endpoints = keycloak.realmUrl() + "/protocol/openid-connect";
        HttpResponse<String> page = send(HttpRequest.newBuilder(UriComponentsBuilder.fromUriString(endpoints + "/auth")
                .queryParam("client_id", application)
                .queryParam("response_type", "code")
                .queryParam("redirect_uri", applicationAddress)
                .queryParam("scope", "openid")
                .queryParam("code_challenge_method", "S256")
                .queryParam("code_challenge", sha256(CODE_VERIFIER))
                .encode().build().toUri()));
        Matcher form = FORM_ACTION.matcher(page.body());
        assertThat(form.find()).as("a sign-in form on: %s", page.body()).isTrue();
        String cookies = page.headers().allValues(HttpHeaders.SET_COOKIE).stream()
                .map(cookie -> cookie.split(";", 2)[0]).collect(Collectors.joining("; "));

        HttpResponse<String> signedIn = send(HttpRequest.newBuilder(URI.create(HtmlUtils.htmlUnescape(form.group(1))))
                .header(HttpHeaders.COOKIE, cookies)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
                .POST(form(Map.of("username", "anna.demo@example.com", "password", "demo-password-for-local-use"))));
        String back = signedIn.headers().firstValue(HttpHeaders.LOCATION).orElse("");
        assertThat(back).as("signed in: %s", signedIn.body()).startsWith(applicationAddress);

        String code = UriComponentsBuilder.fromUriString(back).build().getQueryParams().getFirst("code");
        HttpResponse<String> token = send(HttpRequest.newBuilder(URI.create(endpoints + "/token"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
                .POST(form(Map.of("grant_type", "authorization_code", "client_id", application, "redirect_uri",
                        applicationAddress, "code", code, "code_verifier", CODE_VERIFIER))));
        assertThat(token.statusCode()).as(token.body()).isEqualTo(200);
        return json.readTree(token.body()).required("access_token").asString();
    }

    /** A token with these claims, but with other times and signed with this key. */
    private String sign(JsonNode claims, Instant issuedAt, Instant expiresAt, String keyId, KeyPair key) {
        ObjectNode changed = ((ObjectNode) claims.deepCopy()).put("iat", issuedAt.getEpochSecond())
                .put("exp", expiresAt.getEpochSecond());
        String header = json.writeValueAsString(Map.of("alg", "RS256", "typ", "JWT", "kid", keyId));
        String content = base64(header.getBytes(StandardCharsets.UTF_8)) + "." + base64(json.writeValueAsBytes(changed));
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(key.getPrivate());
            signature.update(content.getBytes(StandardCharsets.UTF_8));
            return content + "." + base64(signature.sign());
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static KeyPair newKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String sha256(String text) {
        try {
            return base64(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static HttpRequest.BodyPublisher form(Map<String, String> fields) {
        return HttpRequest.BodyPublishers.ofString(fields.entrySet().stream()
                .map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&")));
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
