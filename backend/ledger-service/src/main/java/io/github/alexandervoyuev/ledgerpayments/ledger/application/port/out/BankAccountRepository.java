package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.out;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.BankAccountKind;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;

/** The bank's own accounts, which no customer owns. A customer's account is never found here. */
public interface BankAccountRepository {

	/** The ids of the bank's accounts of {@code kind} in {@code currency}, for example its 8 FEE sub-accounts in EUR. */
	List<UUID> findBankAccountIds(BankAccountKind kind, Currency currency);

	/** What the bank's account {@code id} holds; empty if there is no such account. */
	Optional<Money> findBankAccountBalance(UUID id);

}
