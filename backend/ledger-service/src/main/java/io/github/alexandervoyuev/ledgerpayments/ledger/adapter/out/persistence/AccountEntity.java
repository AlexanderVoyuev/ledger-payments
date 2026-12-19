package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account")
class AccountEntity {

	@Id
	private UUID id;

	@Column(updatable = false)
	private UUID ownerId;

	@Enumerated(EnumType.STRING)
	@Column(updatable = false)
	private Currency currency;

	@Column(insertable = false, updatable = false)
	private long balanceMinor;

	@Column(updatable = false)
	private boolean isDefault;

	protected AccountEntity() {
	}

	AccountEntity(Account account) {
		this.id = account.id();
		this.ownerId = account.ownerId();
		this.currency = account.balance().currency();
		this.isDefault = account.isDefault();
	}

	Account toDomain() {
		return new Account(id, ownerId, new Money(balanceMinor, currency), isDefault);
	}

}
