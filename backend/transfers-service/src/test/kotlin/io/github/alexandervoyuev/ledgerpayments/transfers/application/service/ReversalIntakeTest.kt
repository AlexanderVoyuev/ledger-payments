package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalRequestPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL_REQUEST
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@JooqTest
@Import(
    TestcontainersConfiguration::class,
    TransferPersistenceAdapter::class,
    ReversalPersistenceAdapter::class,
    ReversalRequestPersistenceAdapter::class,
    ReversalIntake::class,
)
// Every step is committed, as in the service, so a test can see what a refusal leaves behind.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class ReversalIntakeTest(
    @Autowired private val intake: ReversalIntake,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val jooq: DSLContext,
) {
    /**
     * Before every row, an officer asked with R1 to reverse T1, which is under way. Each row is the next request. A
     * request that the ledger is not asked about leaves nothing behind, so its key is still free (reverse-transfer.md
     * Rules 4 and 5, Q5).
     */
    @ParameterizedTest(name = "{0}, {1}, {2}: {3}")
    @CsvSource(
        "the same officer, R2, T3, Stored",
        "the same officer, R1, T3, KeyTaken",
        "another officer,  R1, T1, AnotherReversal",
    )
    fun storesTheKeyAndItsReversalOrNeither(
        whoAsks: String,
        key: String,
        transfer: String,
        outcome: String,
    ) {
        val officer = OfficerId(UUID.randomUUID())
        val t1 = storedTransfer()
        val first = reversalOf(t1, officer)
        intake.store(first, "R1") shouldBe ReversalIntakeResult.Stored
        val asking = if (whoAsks == "the same officer") officer else OfficerId(UUID.randomUUID())
        val next = reversalOf(if (transfer == "T1") t1 else storedTransfer(), asking)

        intake.store(next, key).toString() shouldBe outcome

        val nextIsStored = outcome == "Stored"
        jooq.fetchCount(TRANSFER_REVERSAL, TRANSFER_REVERSAL.ID.eq(next.id.value)) shouldBe if (nextIsStored) 1 else 0
        reversalOfKey(asking, key) shouldBe
            when (outcome) {
                "Stored" -> next.id.value
                "KeyTaken" -> first.id.value
                else -> null
            }
    }

    private fun reversalOfKey(
        officer: OfficerId,
        key: String,
    ): UUID? =
        jooq.fetchValue(
            TRANSFER_REVERSAL_REQUEST.REVERSAL_ID,
            TRANSFER_REVERSAL_REQUEST.OFFICER_ID
                .eq(officer.value)
                .and(TRANSFER_REVERSAL_REQUEST.IDEMPOTENCY_KEY.eq(key)),
        )

    private fun reversalOf(
        transfer: TransferId,
        officer: OfficerId,
    ) = Reversal.request(
        id = ReversalId(UUID.randomUUID()),
        transfer = transfer,
        officer = officer,
        reason = "Sent twice by mistake, customer called",
        at = Instant.parse("2026-12-30T09:00:00Z"),
    )

    private fun storedTransfer(): TransferId {
        val transfer =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = Instant.parse("2026-12-28T09:00:00Z"),
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(transfer)
        transfers.update(transfer.complete())
        return transfer.id
    }
}
