package io.github.alexandervoyuev.ledgerpayments.ledger.application.port.in;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;

public interface OpenAccountUseCase {

	Account open(Currency currency);

}
