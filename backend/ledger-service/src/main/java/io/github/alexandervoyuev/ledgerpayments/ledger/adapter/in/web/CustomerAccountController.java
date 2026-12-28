package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.FindCustomerAccountUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Any customer's account, on the internal network only: the gateway never routes {@code /internal/**}. A service checks
 * here whose an account is before it moves money (open-account.md Rule 8).
 */
@RestController
class CustomerAccountController {

	private final FindCustomerAccountUseCase findCustomerAccount;

	CustomerAccountController(FindCustomerAccountUseCase findCustomerAccount) {
		this.findCustomerAccount = findCustomerAccount;
	}

	@GetMapping("/internal/customer-accounts/{id}")
	CustomerAccountResponse get(@PathVariable UUID id) {
		return findCustomerAccount.find(id)
			.map(CustomerAccountResponse::from)
			.orElseThrow(() -> new AccountNotFoundException(id));
	}

}
