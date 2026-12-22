package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in.FindBankAccountsUseCase;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountNotFoundException;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The bank's own accounts, on the internal network only: the gateway never routes {@code /internal/**}. A service finds
 * them here to book to them, for example a fee sub-account.
 */
@RestController
class BankAccountController {

	private final FindBankAccountsUseCase findBankAccounts;

	BankAccountController(FindBankAccountsUseCase findBankAccounts) {
		this.findBankAccounts = findBankAccounts;
	}

	@GetMapping("/internal/accounts")
	BankAccountsResponse find(@RequestParam BankAccountKind kind, @RequestParam Currency currency) {
		return BankAccountsResponse.of(findBankAccounts.findIds(kind, currency));
	}

	@GetMapping("/internal/accounts/{id}")
	BankAccountResponse get(@PathVariable UUID id) {
		return BankAccountResponse.of(id,
				findBankAccounts.findBalance(id).orElseThrow(() -> new AccountNotFoundException(id)));
	}

}
