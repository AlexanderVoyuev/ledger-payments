package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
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
import io.kotest.assertions.throwables.shouldThrowExactly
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
    ReversalOutcome::class,
)
// Every step is committed, as in the service, so a test can see what a failure leaves behind.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class ReversalOutcomeTest(
    @Autowired private val outcome: ReversalOutcome,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val reversals: ReversalPersistenceAdapter,
    @Autowired private val jooq: DSLContext,
) {
    /**
     * The first two columns are what is stored when the ledger has confirmed the reversal, the last two what is stored
     * afterwards. In the second and the third row one of the two changes is impossible, so the other must not be kept
     * (reverse-transfer.md Rule 3, Q6).
     */
    @ParameterizedTest(name = "transfer {0}, reversal {1}: stored {2}; then {3}, {4}")
    @CsvSource(
        "COMPLETED, PENDING, true,  REVERSED,  DONE",
        "PENDING,   PENDING, false, PENDING,   PENDING",
        "COMPLETED, DONE,    false, COMPLETED, DONE",
    )
    fun storesThatTheMoneyIsBackInBothRecordsOrInNeither(
        transferBefore: String,
        reversalBefore: String,
        stored: Boolean,
        transferAfter: String,
        reversalAfter: String,
    ) {
        val requested = requestedTransfer()
        transfers.add(requested)
        transfers.update(if (transferBefore == "COMPLETED") requested.complete() else requested.awaitLedger())
        val reversal = reversalOf(requested)
        reversals.add(reversal)
        if (reversalBefore == "DONE") reversals.update(reversal.complete())

        val store = { outcome.store(reversal.complete(), requested.complete().reverse(BOOKED_AT)) }
        if (stored) store() else shouldThrowExactly<IllegalStateException>(store)

        jooq.fetchValue(TRANSFER.STATE, TRANSFER.ID.eq(requested.id.value)) shouldBe transferAfter
        jooq.fetchValue(TRANSFER_REVERSAL.STATE, TRANSFER_REVERSAL.ID.eq(reversal.id.value)) shouldBe reversalAfter
    }

    private fun requestedTransfer() =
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

    private fun reversalOf(transfer: Transfer) =
        Reversal.request(
            id = ReversalId(UUID.randomUUID()),
            transfer = transfer.id,
            officer = OfficerId(UUID.randomUUID()),
            reason = "Sent twice by mistake, customer called",
            at = Instant.parse("2026-12-30T09:00:00Z"),
        )

    private companion object {
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T09:00:01Z")
    }
}
