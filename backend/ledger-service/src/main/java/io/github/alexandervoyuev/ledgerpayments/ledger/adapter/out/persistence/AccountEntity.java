package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.time.Instant;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Account;
import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.AccountStatus;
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

	/** The {@code status} column's values. */
	static final String OPEN = "OPEN";

	static final String CLOSED = "CLOSED";

	@Id
	private UUID id;

	@Column(updatable = false)
	private UUID ownerId;

	@Enumerated(EnumType.STRING)
	@Column(updatable = false)
	private Currency currency;

	@Column(insertable = false, updatable = false)
	private long balanceMinor;

	/** Changes when the account closes. The unique index keeps at most one default per customer and currency. */
	private boolean isDefault;

	@Column(updatable = false)
	private Instant openedAt;

	private String status;

	private Instant closedAt;

	protected AccountEntity() {
	}

	AccountEntity(Account account) {
		this.id = account.id();
		this.ownerId = account.ownerId();
		this.currency = account.balance().currency();
		this.isDefault = account.isDefault();
		this.openedAt = account.openedAt();
		switch (account.status()) {
			case AccountStatus.Open() -> this.status = OPEN;
			case AccountStatus.Closed(Instant at) -> {
				this.status = CLOSED;
				this.closedAt = at;
			}
		}
	}

	Account toDomain() {
		AccountStatus accountStatus = switch (status) {
			case OPEN -> new AccountStatus.Open();
			case CLOSED -> new AccountStatus.Closed(closedAt);
			default -> throw new IllegalStateException("Unknown account status " + status + " of account " + id);
		};
		return new Account(id, ownerId, new Money(balanceMinor, currency), isDefault, openedAt, accountStatus);
	}

}
