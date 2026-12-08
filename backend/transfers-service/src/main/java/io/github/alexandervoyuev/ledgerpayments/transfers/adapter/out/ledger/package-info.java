/**
 * HTTP client of ledger-service's internal API. Every call has a timeout and sends the transfer id as its
 * Idempotency-Key, so a retry never books twice.
 */
package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.out.ledger;
