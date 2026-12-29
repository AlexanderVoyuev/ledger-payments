package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

/** A customer's account, as the ledger knew it when it was asked. The booking checks it again. */
data class CustomerAccount(
    val id: AccountId,
    val owner: CustomerId,
    val availableBalance: Money,
)
