package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.FindCustomerAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(CustomerAccountController.class)
@Import(SecurityConfiguration.class)
class CustomerAccountControllerTest {

	private final MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private FindCustomerAccountUseCase findCustomerAccount;

	CustomerAccountControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	/** Exactly what a transfer needs to know, and no more: not when the account was opened, or if it is the default. */
	@Test
	void showsTheOwnerCurrencyStatusAndAvailableBalanceToAServiceWithThePermissionToBook() {
		given(jwtDecoder.decode("transfers-service-token")).willReturn(Jwt.withTokenValue("transfers-service-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book")
			.build());
		UUID id = UUID.fromString("3c7e1b95-2d4f-4a68-9b03-6f8a5d2e7c14");
		UUID anna = UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64");
		given(findCustomerAccount.find(id)).willReturn(Optional
			.of(new Account(id, anna, new Money(10000, Currency.EUR), true, Instant.parse("2026-12-28T09:00:00Z"))));

		MvcTestResult response = mvc.get().uri("/internal/customer-accounts/{id}", id)
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{"id": "3c7e1b95-2d4f-4a68-9b03-6f8a5d2e7c14", "ownerId": "6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64",
				 "currency": "EUR", "status": "OPEN", "availableBalanceMinor": 10000}""");
	}

}
