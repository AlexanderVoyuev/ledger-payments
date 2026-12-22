package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.alexandervoyuev.ledgerpayments.ledger.domain.model.Currency;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface AccountJpaRepository extends JpaRepository<AccountEntity, UUID> {

	Optional<AccountEntity> findByIdAndKind(UUID id, String kind);

	@Query("SELECT a.id FROM AccountEntity a WHERE a.kind = :kind AND a.currency = :currency")
	List<UUID> findIdsByKindAndCurrency(String kind, Currency currency);

	long countByOwnerIdAndCurrencyAndStatus(UUID ownerId, Currency currency, String status);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT a FROM AccountEntity a WHERE a.ownerId = :ownerId AND a.currency = :currency AND a.status = :status "
			+ "ORDER BY a.id")
	List<AccountEntity> findForUpdateInIdOrder(UUID ownerId, Currency currency, String status);

}
