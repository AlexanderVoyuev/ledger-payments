package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;

public interface FindBankAccountsUseCase {

	/** The ids of the bank's own accounts of {@code kind} in {@code currency}; never a customer's account. */
	List<UUID> findIds(BankAccountKind kind, Currency currency);

	/** What the bank's account {@code id} holds; empty if there is no such account of the bank. */
	Optional<Money> findBalance(UUID id);

}
