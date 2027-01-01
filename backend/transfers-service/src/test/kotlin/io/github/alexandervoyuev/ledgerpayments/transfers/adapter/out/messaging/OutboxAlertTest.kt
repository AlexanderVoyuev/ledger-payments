package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

/** No relay runs in this slice, so events wait until the test marks them. */
@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(TestcontainersConfiguration::class)
internal class OutboxAlertTest(
    @Autowired private val jooq: DSLContext,
    @Autowired json: JsonMapper,
) {
    private var now = Instant.EPOCH
    private val clock = ClockShowing { now }
    private val outbox = OutboxWriter(jooq, json, clock)
    private val alert = OutboxAlert(jooq, clock)
    private val logger = LoggerFactory.getLogger(OutboxAlert::class.java) as Logger
    private val log = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun readTheLog() {
        log.start()
        logger.addAppender(log)
    }

    @AfterEach
    fun stopReadingTheLog() {
        logger.detachAppender(log)
    }

    /**
     * One ERROR line once the oldest waiting event is 5 minutes old, however often it is checked, and one INFO line
     * when that is over (publish-transfer-events.md Q7). What counts is how long an event has waited: the ledger booked
     * these transfers hours before the recovery job learned of it.
     */
    @Test
    fun alertsOnceWhenTheOldestEventHasWaitedFiveMinutesAndSaysWhenThatIsOver() {
        storeEventAt("10:00:00")
        storeEventAt("10:04:00")

        linesAt("10:04:59.999999") shouldBe emptyList()
        linesAt("10:05:00") shouldBe
            listOf(
                Level.ERROR to
                    "The oldest unpublished event of transfers.events has waited 5 minutes, and 2 events are waiting",
            )
        linesAt("10:05:05") shouldBe emptyList()

        jooq.update(OUTBOX_EVENT).set(OUTBOX_EVENT.PUBLISHED_AT, now).execute()
        linesAt("10:05:10") shouldBe
            listOf(Level.INFO to "No event of transfers.events has waited 5 minutes any more")
        linesAt("10:05:15") shouldBe emptyList()
    }

    private fun linesAt(time: String): List<Pair<Level, String>> {
        now = today(time)
        log.list.clear()
        alert.checkOldestWaitingEvent()
        return log.list.map { it.level to it.formattedMessage }
    }

    private fun storeEventAt(time: String) {
        now = today(time)
        outbox.publish(completedTransfer(), today("03:00:00"))
    }

    private fun completedTransfer() =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = today("02:59:59"),
            ).complete()

    private fun today(time: String): Instant = Instant.parse("2026-12-31T${time}Z")
}
