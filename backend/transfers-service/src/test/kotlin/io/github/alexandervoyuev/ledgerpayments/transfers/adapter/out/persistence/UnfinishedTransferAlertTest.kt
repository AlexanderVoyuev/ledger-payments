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
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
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

/** No recovery job runs in this slice, so the transfers stay as the test stores them. */
@JooqTest
@Import(TestcontainersConfiguration::class, TransferPersistenceAdapter::class)
internal class UnfinishedTransferAlertTest(
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired jooq: DSLContext,
) {
    private var now = Instant.EPOCH
    private val alert = UnfinishedTransferAlert(jooq, ClockShowing { now })
    private val logger = LoggerFactory.getLogger(UnfinishedTransferAlert::class.java) as Logger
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

    /** Each transfer raises it once, so one that stays stuck does not hide the next (send-transfer.md Q10). */
    @Test
    fun alertsOnceAboutEveryTransferThatIsUnfinishedAfterAnHour() {
        val pending = stored(at = "09:00:00") { it.awaitLedger() }
        val crashed = stored(at = "09:00:01")
        stored(at = "09:00:00") { it.complete() }
        stored(at = "09:00:00") { it.reject(TransferRejection.InsufficientFunds) }
        val later = stored(at = "09:30:00") { it.awaitLedger() }

        alertsAt("09:59:59.999999") shouldBe emptyList()
        alertsAt("10:00:01") shouldBe
            listOf("Transfers without an answer from the ledger for 60 minutes: 2, ${named(listOf(pending, crashed))}")
        alertsAt("10:29:59.999999") shouldBe emptyList()
        alertsAt("10:30:00") shouldBe
            listOf("Transfers without an answer from the ledger for 60 minutes: 1, ${named(listOf(later))}")
        alertsAt("10:30:05") shouldBe emptyList()
    }

    /** After a long outage there can be thousands, and one line must stay readable. */
    @Test
    fun namesTheTenOldestTransfersAndCountsAll() {
        val late = List(11) { second -> stored(at = "09:00:%02d".format(second)) { it.awaitLedger() } }

        alertsAt("10:01:00") shouldBe
            listOf("Transfers without an answer from the ledger for 60 minutes: 11, ${named(late.take(10))}")
    }

    private fun named(oldest: List<Transfer>) = "oldest first: ${oldest.map { it.id.value }}"

    private fun alertsAt(time: String): List<String> {
        now = today(time)
        log.list.clear()
        alert.checkForLateTransfers()
        log.list.forEach { it.level shouldBe Level.ERROR }
        return log.list.map { it.formattedMessage }
    }

    private fun stored(
        at: String,
        outcome: (Transfer) -> Transfer = { it },
    ): Transfer {
        val requested =
            Transfer
                .request(
                    id = TransferId(UUID.randomUUID()),
                    sender = CustomerId(UUID.randomUUID()),
                    from = AccountId(UUID.randomUUID()),
                    to = AccountId(UUID.randomUUID()),
                    amount = Money(5000, Currency.EUR),
                    fee = Fee(50),
                    at = today(at),
                ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))
        transfers.add(requested)
        return outcome(requested).also { if (it != requested) transfers.update(it) }
    }

    private fun today(time: String): Instant = Instant.parse("2026-12-29T${time}Z")
}
