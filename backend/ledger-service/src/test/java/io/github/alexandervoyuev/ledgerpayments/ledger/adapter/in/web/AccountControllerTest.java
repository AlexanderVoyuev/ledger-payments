package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(AccountController.class)
class AccountControllerTest {

	private final MockMvcTester mvc;

	@MockitoBean
	private OpenAccountUseCase openAccount;

	@MockitoBean
	private GetAccountUseCase getAccount;

	AccountControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	@Test
	void returnsTheIdAndLocationOfTheOpenedAccount() {
		UUID id = UUID.fromString("3f2b8a54-0c1d-4e6f-9a7b-5d8e1c2f4a60");
		given(openAccount.open(Currency.EUR)).willReturn(new Account(id, new Money(0L, Currency.EUR)));

		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "c1a9e0b7-52d4-4f0a-8b36-7e4d2f9a1c58")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "EUR"}""")
			.exchange();

		assertThat(response).hasStatus(201)
			.hasHeader("Location", "/api/v1/accounts/3f2b8a54-0c1d-4e6f-9a7b-5d8e1c2f4a60");
		assertThat(response).bodyJson().extractingPath("$.id").isEqualTo("3f2b8a54-0c1d-4e6f-9a7b-5d8e1c2f4a60");
	}

	@Test
	void refusesToOpenAnAccountWithoutACurrency() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "5f0c1c52-7f0e-4c0e-9d55-0a4a3f1f8f11")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesToOpenAnAccountInAnUnsupportedCurrency() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "0d7b8f0e-3c55-4b0b-8a3e-6a1f2f7c9d42")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"currency": "GBP"}""")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void showsTheCurrencyAndBalanceOfAnAccount() {
		UUID id = UUID.fromString("8c4d6e2f-1b3a-4957-8f60-2a9c7e5d3b14");
		given(getAccount.get(id)).willReturn(Optional.of(new Account(id, new Money(5000L, Currency.EUR))));

		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", id).exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isStrictlyEqualTo("""
				{
				  "id": "8c4d6e2f-1b3a-4957-8f60-2a9c7e5d3b14",
				  "currency": "EUR",
				  "status": "OPEN",
				  "ledgerBalanceMinor": 5000,
				  "availableBalanceMinor": 5000
				}""");
	}

	@Test
	void refusesMalformedJson() {
		MvcTestResult response = mvc.post().uri("/api/v1/accounts")
			.header("Idempotency-Key", "a7e3d5c1-9b24-4c68-8f17-3d6b0e2a4f95")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"currency\": ")
			.exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(openAccount);
	}

	@Test
	void refusesAnAccountIdThatIsNotAUuid() {
		MvcTestResult response = mvc.get().uri("/api/v1/accounts/not-a-uuid").exchange();

		assertThat(response).hasStatus(400).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
		verifyNoInteractions(getAccount);
	}

	@Test
	void reportsAnUnknownAccountAsNotFound() {
		UUID id = UUID.fromString("e2d90b47-6a1c-4f38-b5d2-7c0f8a3e1b96");
		given(getAccount.get(id)).willReturn(Optional.empty());

		MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", id).exchange();

		assertThat(response).hasStatus(404).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_FOUND");
	}

}
