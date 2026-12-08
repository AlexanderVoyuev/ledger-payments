/**
 * The double-entry model: accounts, journal entries, postings, money. Plain Java, no framework types.
 * The ledger is the only service that writes money, so every booking is one local transaction.
 */
package io.github.alexandervoyuev.ledgerpayments.ledger.domain;
