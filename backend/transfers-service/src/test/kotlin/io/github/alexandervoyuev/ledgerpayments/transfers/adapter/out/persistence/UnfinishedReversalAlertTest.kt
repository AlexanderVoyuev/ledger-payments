package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.alexandervoyuev.ledgerpayments.transfers.ClockShowing
import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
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
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import java.time.Instant
import java.util.UUID

/** No recovery job runs in this slice, so the reversals stay as the test stores them. */
@JooqTest
@Import(TestcontainersConfiguration::class, TransferPersistenceAdapter::class, ReversalPersistenceAdapter::class)
internal class UnfinishedReversalAlertTest(
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val reversals: ReversalPersistenceAdapter,
    @Autowired jooq: DSLContext,
) {
    private var now = Instant.EPOCH
    private val alert = UnfinishedReversalAlert(jooq, ClockShowing { now })
    private val logger = LoggerFactory.getLogger(UnfinishedReversalAlert::class.java) as Logger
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
     * Each reversal raises it once, so one that stays stuck does not hide the next. The hour starts when the officer
     * asked, and the bank looks a reversal up by its transfer, so the transfers are named (reverse-transfer.md Rule 6).
     */
    @Test
    fun alertsOnceAboutEveryReversalThatIsPendingAfterAnHour() {
        val first = askedToReverse(at = "09:00:00")
        val second = askedToReverse(at = "09:00:01")
        askedToReverse(at = "09:00:00") { it.complete() }
        askedToReverse(at = "09:00:00") { it.refuse(ReversalRefusal.InsufficientFunds) }
        val later = askedToReverse(at = "09:30:00")

        alertsAt("09:59:59.999999") shouldBe emptyList()
        alertsAt("10:00:01") shouldBe listOf(alertAbout(first, second))
        alertsAt("10:29:59.999999") shouldBe emptyList()
        alertsAt("10:30:00") shouldBe listOf(alertAbout(later))
        alertsAt("10:30:05") shouldBe emptyList()
    }

    private fun alertAbout(vararg oldestFirst: Reversal) =
        "Reversals without an answer from the ledger for 60 minutes: ${oldestFirst.size}, " +
            "their transfers, oldest first: ${oldestFirst.map { it.transfer.value }}"

    private fun alertsAt(time: String): List<String> {
        now = today(time)
        log.list.clear()
        alert.checkForLateReversals()
        log.list.forEach { it.level shouldBe Level.ERROR }
        return log.list.map { it.formattedMessage }
    }

    /** The transfer is a day older than its reversal. */
    private fun askedToReverse(
        at: String,
        outcome: (Reversal) -> Reversal = { it },
    ): Reversal {
        val requested =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = Instant.parse("2026-12-29T09:00:00Z"),
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(requested)
        transfers.update(requested.complete())
        val asked =
            Reversal.request(
                id = ReversalId(UUID.randomUUID()),
                transfer = requested.id,
                officer = OfficerId(UUID.randomUUID()),
                reason = "Sent twice by mistake, customer called",
                at = today(at),
            )
        reversals.add(asked) shouldBe true
        return outcome(asked).also { if (it != asked) reversals.update(it) }
    }

    private fun today(time: String): Instant = Instant.parse("2026-12-30T${time}Z")
}
