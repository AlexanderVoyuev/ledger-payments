package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.TransferReversalRequestRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL_REQUEST
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRequest
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import java.time.Duration
import java.time.Instant
import java.util.UUID

@JooqTest
@Import(
    TestcontainersConfiguration::class,
    ReversalRequestPersistenceAdapter::class,
    ReversalPersistenceAdapter::class,
    TransferPersistenceAdapter::class,
)
internal class ReversalRequestPersistenceAdapterTest(
    @Autowired private val requests: ReversalRequestPersistenceAdapter,
    @Autowired private val reversals: ReversalPersistenceAdapter,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val jooq: DSLContext,
) {
    /**
     * Before every row, an officer's request with R1 asked for a first reversal. Each row is another request, for a
     * second one (reverse-transfer.md Rule 5).
     */
    @ParameterizedTest(name = "{0}, {1}, {2} later: the key belongs to the {3} reversal")
    @CsvSource(
        "the same officer, R1, PT0S,               first",
        "the same officer, R1, PT23H59M59.999999S, first",
        "the same officer, R1, PT24H,              second",
        "the same officer, R2, PT0S,               second",
        "another officer,  R1, PT0S,               second",
    )
    fun letsOnlyTheFirstRequestClaimAnOfficersKeyFor24Hours(
        whoAsks: String,
        key: String,
        later: Duration,
        owner: String,
    ) {
        val officer = OfficerId(UUID.randomUUID())
        val asking = if (whoAsks == "the same officer") officer else OfficerId(UUID.randomUUID())
        val first = ReversalId(UUID.randomUUID())
        val second = ReversalId(UUID.randomUUID())
        requests.claim(ReversalRequest(officer, "R1", first, NINE)) shouldBe true

        val claimed = requests.claim(ReversalRequest(asking, key, second, NINE + later))

        claimed shouldBe (owner == "second")
        stored(asking, key) shouldBe
            when (owner) {
                "first" -> TransferReversalRequestRecord(asking.value, key, first.value, NINE)
                "second" -> TransferReversalRequestRecord(asking.value, key, second.value, NINE + later)
                else -> error(owner)
            }
    }

    /**
     * An officer's request with R1 asked for a reversal, and this became of it. After a refusal, a request with R9
     * asked again and the transfer was reversed, but R1 still leads to its own refusal (Rule 4, Q5). Then someone sends
     * a key.
     */
    @ParameterizedTest(name = "{3}; {0}, {1}, {2} later: {4}")
    @CsvSource(
        "the same officer, R1, PT0S,               pending,            found",
        "the same officer, R1, PT0S,               done,               found",
        "the same officer, R1, PT0S,               insufficient funds, found",
        "the same officer, R1, PT0S,               account closed,     found",
        "the same officer, R1, PT0S,               nothing to reverse, found",
        "the same officer, R1, PT23H59M59.999999S, done,               found",
        "the same officer, R1, PT24H,              done,               nothing",
        "the same officer, R2, PT0S,               done,               nothing",
        "another officer,  R1, PT0S,               done,               nothing",
    )
    fun findsTheReversalThatARememberedKeyAskedFor(
        whoAsks: String,
        key: String,
        later: Duration,
        became: String,
        outcome: String,
    ) {
        val officer = OfficerId(UUID.randomUUID())
        val asking = if (whoAsks == "the same officer") officer else OfficerId(UUID.randomUUID())
        val transfer = completedTransfer()
        val asked = storedReversalOf(transfer, officer, "R1")
        val reversal =
            when (became) {
                "pending" -> asked
                "done" -> asked.complete()
                "insufficient funds" -> asked.refuse(ReversalRefusal.InsufficientFunds)
                "account closed" -> asked.refuse(ReversalRefusal.AccountClosed)
                "nothing to reverse" -> asked.refuse(ReversalRefusal.NothingToReverse)
                else -> error(became)
            }
        if (reversal != asked) reversals.update(reversal)
        if (reversal.state is ReversalState.Refused) {
            reversals.update(storedReversalOf(transfer, officer, "R9").complete())
        }

        val found = requests.findReversal(asking, key, NINE + later)

        found shouldBe if (outcome == "found") reversal else null
    }

    private fun storedReversalOf(
        transfer: TransferId,
        officer: OfficerId,
        key: String,
    ): Reversal {
        val asked =
            Reversal.request(
                id = ReversalId(UUID.randomUUID()),
                transfer = transfer,
                officer = officer,
                reason = "Sent twice by mistake, customer called",
                at = NINE,
            )
        requests.claim(ReversalRequest(officer, key, asked.id, NINE)) shouldBe true
        reversals.add(asked) shouldBe true
        return asked
    }

    private fun completedTransfer(): TransferId {
        val transfer =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = NINE,
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(transfer)
        transfers.update(transfer.complete())
        return transfer.id
    }

    private fun stored(
        officer: OfficerId,
        key: String,
    ): TransferReversalRequestRecord? =
        jooq.fetchOne(
            TRANSFER_REVERSAL_REQUEST,
            TRANSFER_REVERSAL_REQUEST.OFFICER_ID
                .eq(officer.value)
                .and(TRANSFER_REVERSAL_REQUEST.IDEMPOTENCY_KEY.eq(key)),
        )

    private companion object {
        val NINE: Instant = Instant.parse("2026-12-30T09:00:00.123456Z")
    }
}
