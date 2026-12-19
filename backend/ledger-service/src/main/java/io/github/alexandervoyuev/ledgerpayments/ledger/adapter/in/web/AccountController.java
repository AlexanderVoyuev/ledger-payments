package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.net.URI;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.GetAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Opened;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountResult.Replayed;
import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.OpenAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

	/** Marks the first response, sent again to a retry with the same Idempotency-Key. */
	private static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

	private final OpenAccountUseCase openAccount;

	private final GetAccountUseCase getAccount;

	AccountController(OpenAccountUseCase openAccount, GetAccountUseCase getAccount) {
		this.openAccount = openAccount;
		this.getAccount = getAccount;
	}

	@PostMapping
	ResponseEntity<AccountResponse> open(@AuthenticationPrincipal Jwt customer,
			@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
			@Valid @RequestBody OpenAccountRequest request) {
		OpenAccountResult result = openAccount.open(customerId(customer), idempotencyKey,
				Currency.of(request.currency()));
		Account account = result.account();
		ResponseEntity.BodyBuilder created = ResponseEntity.created(URI.create("/api/v1/accounts/" + account.id()));
		ResponseEntity.BodyBuilder answer = switch (result) {
			case Opened _ -> created;
			case Replayed _ -> created.header(IDEMPOTENT_REPLAYED, "true");
		};
		return answer.body(AccountResponse.from(account));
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
