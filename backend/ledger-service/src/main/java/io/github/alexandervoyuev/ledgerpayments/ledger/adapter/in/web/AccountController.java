package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.net.URI;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

	private final OpenAccountUseCase openAccount;

	private final GetAccountUseCase getAccount;

	AccountController(OpenAccountUseCase openAccount, GetAccountUseCase getAccount) {
		this.openAccount = openAccount;
		this.getAccount = getAccount;
	}

	@PostMapping
	ResponseEntity<AccountResponse> open(@AuthenticationPrincipal Jwt customer,
			@Valid @RequestBody OpenAccountRequest request) {
		Account account = openAccount.open(customerId(customer), Currency.of(request.currency()));
		return ResponseEntity.created(URI.create("/api/v1/accounts/" + account.id()))
			.body(AccountResponse.from(account));
	}

	@GetMapping("/{id}")
	AccountResponse get(@AuthenticationPrincipal Jwt customer, @PathVariable UUID id) {
		return getAccount.get(id, customerId(customer))
			.map(AccountResponse::from)
			.orElseThrow(() -> new AccountNotFoundException(id));
	}

	/** {@link SecurityConfiguration} lets only a token whose customer id is a UUID through. */
	private static UUID customerId(Jwt customer) {
		return UUID.fromString(customer.getSubject());
	}

}
