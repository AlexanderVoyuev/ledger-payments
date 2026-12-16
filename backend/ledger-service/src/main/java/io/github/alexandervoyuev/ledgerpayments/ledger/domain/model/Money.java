package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/** An amount in minor units: 5000 EUR is 50.00 EUR. */
public record Money(long amountMinor, Currency currency) {
}
