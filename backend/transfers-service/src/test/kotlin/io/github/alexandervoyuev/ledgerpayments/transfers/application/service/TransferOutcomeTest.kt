package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging.OutboxWriter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.BookingResult
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(
    TestcontainersConfiguration::class,
    TransferPersistenceAdapter::class,
    OutboxWriter::class,
    TransferOutcome::class,
)
// Every step is committed, as in the service, so a test can see what a failure leaves behind.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class TransferOutcomeTest(
    @Autowired private val outcome: TransferOutcome,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired dataSource: DataSource,
) {
    private val jdbc = JdbcClient.create(dataSource)

    /**
     * An outcome without its event would never be published, and an event without its outcome would not be true. While
     * nobody knows the outcome, there is no event (publish-transfer-events.md Rule 1, Q1).
     */
    @ParameterizedTest(name = "the ledger {0}, the outbox {1} the event: {2}, {3}")
    @CsvSource(
        nullValues = ["-"],
        value = [
            "books,           takes,   COMPLETED, TRANSFER_COMPLETED",
            "books,           refuses, REQUESTED, -",
            "refuses,         takes,   REJECTED,  TRANSFER_REJECTED",
            "refuses,         refuses, REQUESTED, -",
            "does not answer, takes,   PENDING,   -",
        ],
    )
    fun storesTheOutcomeAndItsEventOrNeither(
        answer: String,
        outbox: String,
        state: String,
        event: String?,
    ) {
        val t1 = requestedTransfer()
        val decide = { outcome.decide(t1.id, answerOf(answer)) }

        if (outbox == "takes") {
            decide()
        } else {
            whileTheOutboxRefusesEventsOf(t1) { shouldThrow<DataIntegrityViolationException>(decide) }
        }

        stateOf(t1) shouldBe state
        eventsOf(t1) shouldBe listOfNotNull(event)
    }

    private fun answerOf(name: String) =
        when (name) {
            "books" -> BookingResult.Booked(Instant.parse("2026-12-31T09:00:00Z"))
            "refuses" -> BookingResult.Refused(TransferRejection.InsufficientFunds)
            else -> BookingResult.Unknown
        }

    /** Only those of [transfer], because the tests share the table. */
    private fun whileTheOutboxRefusesEventsOf(
        transfer: Transfer,
        work: () -> Unit,
    ) {
        val refusal = "CHECK (event_key <> '${transfer.id.value}')"
        jdbc.sql("ALTER TABLE outbox_event ADD CONSTRAINT refused_by_the_test $refusal").update()
        try {
            work()
        } finally {
            jdbc.sql("ALTER TABLE outbox_event DROP CONSTRAINT refused_by_the_test").update()
        }
    }

    private fun stateOf(transfer: Transfer): String =
        jdbc
            .sql("SELECT state FROM transfer WHERE id = :id")
            .param("id", transfer.id.value)
            .query(String::class.java)
            .single()

    /** The types of the events that wait in the outbox, in order. */
    private fun eventsOf(transfer: Transfer): List<String?> =
        jdbc
            .sql("SELECT payload ->> 'type' FROM outbox_event WHERE event_key = :id ORDER BY seq")
            .param("id", transfer.id.value)
            .query(String::class.java)
            .list()

    private fun requestedTransfer(): Transfer =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-31T09:00:00Z"),
            ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
            .also(transfers::add)
}
