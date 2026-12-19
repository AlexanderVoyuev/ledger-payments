package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** An amount in minor units of its currency: 5000 in EUR (cents) is 50.00 EUR. */
public record Money(long amountMinor, Currency currency) {
}
