package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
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
        MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", accountId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response);
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

}
