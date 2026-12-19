package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import org.springframework.data.jpa.repository.JpaRepository;

interface AccountJpaRepository extends JpaRepository<AccountEntity, UUID> {

	long countByOwnerIdAndCurrency(UUID ownerId, Currency currency);

}
