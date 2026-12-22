package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.FindBankAccountsUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(BankAccountController.class)
@Import(SecurityConfiguration.class)
class BankAccountControllerTest {

	private final MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private FindBankAccountsUseCase findBankAccounts;

	BankAccountControllerTest(@Autowired MockMvcTester mvc) {
		this.mvc = mvc;
	}

	/**
	 * A service finds the bank's own accounts by kind and currency (book-journal-entry.md Q5), for example the fee
	 * sub-accounts it books fees to.
	 */
	@Test
	void listsTheBanksAccountsOfAKindInACurrencyForAServiceWithThePermissionToBook() {
		givenTheTransfersServiceToken();
		given(findBankAccounts.findIds(BankAccountKind.FEE, Currency.EUR))
			.willReturn(List.of(UUID.fromString("0b4e2c71-9a3d-4f58-8e16-7c2d5a9f3b04"),
					UUID.fromString("5f9a1d3c-6e2b-4a87-b0c4-1e8d7f2a6c93")));

		MvcTestResult response = mvc.get().uri("/internal/accounts?kind=FEE&currency=EUR")
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isEqualTo("""
				{"items": [
				  {"id": "0b4e2c71-9a3d-4f58-8e16-7c2d5a9f3b04"},
				  {"id": "5f9a1d3c-6e2b-4a87-b0c4-1e8d7f2a6c93"}]}""");
	}

	/** A service reads what one of the bank's accounts holds, for example a fee sub-account after a booking. */
	@Test
	void readsTheBalanceOfABankAccountForAServiceWithThePermissionToBook() {
		givenTheTransfersServiceToken();
		UUID fee = UUID.fromString("0b4e2c71-9a3d-4f58-8e16-7c2d5a9f3b04");
		given(findBankAccounts.findBalance(fee)).willReturn(Optional.of(new Money(50, Currency.EUR)));

		MvcTestResult response = mvc.get().uri("/internal/accounts/{id}", fee)
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.exchange();

		assertThat(response).hasStatus(200);
		assertThat(response).bodyJson().isEqualTo("""
				{"id": "0b4e2c71-9a3d-4f58-8e16-7c2d5a9f3b04", "currency": "EUR", "ledgerBalanceMinor": 50}""");
	}

	/**
	 * An id the bank has no account for, such as a customer's account, is "account not found", as on the customer API.
	 */
	@Test
	void answersAccountNotFoundForAnIdThatIsNotOneOfTheBanksAccounts() {
		givenTheTransfersServiceToken();
		UUID unknown = UUID.fromString("9d3f6a2c-4b8e-4c71-a0d5-2e7b9f1c8a46");
		given(findBankAccounts.findBalance(unknown)).willReturn(Optional.empty());

		MvcTestResult response = mvc.get().uri("/internal/accounts/{id}", unknown)
			.header(HttpHeaders.AUTHORIZATION, "Bearer transfers-service-token")
			.exchange();

		assertThat(response).hasStatus(404).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_FOUND");
	}

	/** The calling service signs in as itself, with the permission to book (book-journal-entry.md Q11). */
	private void givenTheTransfersServiceToken() {
		given(jwtDecoder.decode("transfers-service-token")).willReturn(Jwt.withTokenValue("transfers-service-token")
			.header("alg", "RS256")
			.subject("transfers-service")
			.claim("scope", "ledger:book")
			.build());
	}

}
