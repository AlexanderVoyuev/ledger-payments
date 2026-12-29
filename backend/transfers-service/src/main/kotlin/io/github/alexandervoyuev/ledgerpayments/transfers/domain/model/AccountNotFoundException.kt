package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/**
 * There is no such account, or it is not one this transfer may use: not the sender's own (send-transfer.md Rule 1), or
 * one of the bank's as the receiver (Rule 2). All look the same.
 */
class AccountNotFoundException(
    id: AccountId,
) : RuntimeException("Account ${id.value} was not found")
