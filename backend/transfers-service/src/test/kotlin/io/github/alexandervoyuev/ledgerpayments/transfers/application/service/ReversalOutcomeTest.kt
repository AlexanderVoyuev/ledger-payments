package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging.OutboxWriter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REVERSAL
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalResult
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalRefusal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.jooq.impl.DSL.jsonbGetAttributeAsText
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(
    TestcontainersConfiguration::class,
    TransferPersistenceAdapter::class,
    ReversalPersistenceAdapter::class,
    OutboxWriter::class,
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

        val store = { outcome.store(reversal.complete(), requested.complete(), BOOKED_AT) }
        if (stored) store() else shouldThrowExactly<IllegalStateException>(store)

        jooq.fetchValue(TRANSFER.STATE, TRANSFER.ID.eq(requested.id.value)) shouldBe transferAfter
        jooq.fetchValue(TRANSFER_REVERSAL.STATE, TRANSFER_REVERSAL.ID.eq(reversal.id.value)) shouldBe reversalAfter
    }

    /**
     * The money is back in both records and in an event, or in none of them. Only that is told: a reversal that the
     * ledger refused changes nothing for the transfer (publish-transfer-events.md Rule 1, Q2).
     */
    @ParameterizedTest(name = "the ledger {0}, the outbox {1} the event: {2}, {3}, {4}")
    @CsvSource(
        nullValues = ["-"],
        value = [
            "confirms,        takes,   REVERSED,  DONE,    TRANSFER_REVERSED",
            "confirms,        refuses, COMPLETED, PENDING, -",
            "refuses,         takes,   COMPLETED, REFUSED, -",
            "does not answer, takes,   COMPLETED, PENDING, -",
        ],
    )
    fun storesTheReversalAndItsEventOrNeither(
        answer: String,
        outbox: String,
        transferAfter: String,
        reversalAfter: String,
        event: String?,
    ) {
        val requested = requestedTransfer()
        val completed = requested.complete()
        transfers.add(requested)
        transfers.update(completed)
        val pending = reversalOf(completed).also(reversals::add)
        val decide = { outcome.decide(pending, completed, answerOf(answer)) }

        if (outbox == "takes") {
            decide()
        } else {
            whileTheOutboxRefusesEventsOf(completed) { shouldThrow<DataIntegrityViolationException>(decide) }
        }

        jooq.fetchValue(TRANSFER.STATE, TRANSFER.ID.eq(completed.id.value)) shouldBe transferAfter
        jooq.fetchValue(TRANSFER_REVERSAL.STATE, TRANSFER_REVERSAL.ID.eq(pending.id.value)) shouldBe reversalAfter
        eventsOf(completed) shouldBe listOfNotNull(event)
    }

    private fun answerOf(name: String) =
        when (name) {
            "confirms" -> ReversalResult.Reversed(BOOKED_AT)
            "refuses" -> ReversalResult.Refused(ReversalRefusal.InsufficientFunds)
            else -> ReversalResult.Unknown
        }

    /** Only those of [transfer], because the tests share the table. */
    private fun whileTheOutboxRefusesEventsOf(
        transfer: Transfer,
        work: () -> Unit,
    ) {
        val refusal = "CHECK (event_key <> '${transfer.id.value}')"
        jooq.execute("ALTER TABLE outbox_event ADD CONSTRAINT refused_by_the_test $refusal")
        try {
            work()
        } finally {
            jooq.execute("ALTER TABLE outbox_event DROP CONSTRAINT refused_by_the_test")
        }
    }

    /** The types of the events that wait in the outbox, in order. */
    private fun eventsOf(transfer: Transfer): List<String?> =
        jooq
            .select(jsonbGetAttributeAsText(OUTBOX_EVENT.PAYLOAD, "type"))
            .from(OUTBOX_EVENT)
            .where(OUTBOX_EVENT.EVENT_KEY.eq(transfer.id.value))
            .orderBy(OUTBOX_EVENT.SEQ)
            .fetch { it.value1() }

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
