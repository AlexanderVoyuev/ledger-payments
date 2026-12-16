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
	ResponseEntity<AccountResponse> open(@Valid @RequestBody OpenAccountRequest request) {
		Account account = openAccount.open(Currency.of(request.currency()));
		return ResponseEntity.created(URI.create("/api/v1/accounts/" + account.id()))
			.body(AccountResponse.from(account));
	}

	@GetMapping("/{id}")
	AccountResponse get(@PathVariable UUID id) {
		return getAccount.get(id).map(AccountResponse::from).orElseThrow(() -> new AccountNotFoundException(id));
	}

}
