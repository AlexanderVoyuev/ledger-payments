package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.util.UUID

/** An account in `ledger-service`. This service knows no more about it than the ledger tells. */
@JvmInline
value class AccountId(
    val value: UUID,
)

/** The permanent id of a customer, the `sub` of their token. */
@JvmInline
value class CustomerId(
    val value: UUID,
)

@JvmInline
value class TransferId(
    val value: UUID,
)

@JvmInline
value class ReversalId(
    val value: UUID,
)

/** The permanent id of a bank officer, the `sub` of their token. */
@JvmInline
value class OfficerId(
    val value: UUID,
)
