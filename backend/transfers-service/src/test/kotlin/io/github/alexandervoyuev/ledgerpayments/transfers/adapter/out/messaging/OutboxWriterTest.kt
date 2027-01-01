package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(TestcontainersConfiguration::class, OutboxWriter::class)
internal class OutboxWriterTest(
    @Autowired private val outbox: OutboxWriter,
    @Autowired private val jooq: DSLContext,
    @Autowired private val json: JsonMapper,
) {
    /**
     * An event says everything about its transfer, and nothing else, such as who sent it (publish-transfer-events.md
     * Rule 2, Q4). It names a fee of zero too, or a consumer could not tell "no fee" from "unknown". Its type and
     * version tell a consumer which contract it follows (Rule 7).
     */
    @ParameterizedTest(name = "{0}, {1}, fee {2}: {3}")
    @CsvSource(
        nullValues = ["-"],
        value = [
            "booked,   -,                  50, TRANSFER_COMPLETED, completedAt",
            "booked,   -,                  0,  TRANSFER_COMPLETED, completedAt",
            "refused,  INSUFFICIENT_FUNDS, 50, TRANSFER_REJECTED,  rejectedAt",
            "refused,  ACCOUNT_CLOSED,     50, TRANSFER_REJECTED,  rejectedAt",
            "refused,  CURRENCY_MISMATCH,  50, TRANSFER_REJECTED,  rejectedAt",
            "reversed, -,                  50, TRANSFER_REVERSED,  reversedAt",
        ],
    )
    fun writesEverythingAboutTheTransferIntoItsEvent(
        outcome: String,
        why: String?,
        feeMinor: Int,
        type: String,
        time: String,
    ) {
        val requested = requestedTransfer(Fee(feeMinor.toLong()))
        val ended =
            when (outcome) {
                "booked" -> requested.complete()
                "refused" -> requested.reject(reasonOf(why))
                else -> requested.complete().reverse(AT)
            }

        outbox.publish(ended, AT)

        val written = jooq.fetchSingle(OUTBOX_EVENT, OUTBOX_EVENT.EVENT_KEY.eq(ended.id.value)).payload.data()
        json.readValue(written, Map::class.java) shouldBe
            mapOf(
                "type" to type,
                "version" to 1,
                "transferId" to "f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607",
                "fromAccountId" to "0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b",
                "toAccountId" to "7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f",
                "amountMinor" to 5000,
                "feeMinor" to feeMinor,
                "currency" to "EUR",
                "createdAt" to "2026-12-31T08:58:00.123456Z",
                time to "2026-12-31T10:00:00.654321Z",
            ) + listOfNotNull(why?.let { "rejectionReason" to it })
    }

    private fun reasonOf(code: String?) =
        when (code) {
            "INSUFFICIENT_FUNDS" -> TransferRejection.InsufficientFunds
            "ACCOUNT_CLOSED" -> TransferRejection.AccountClosed
            else -> TransferRejection.CurrencyMismatch
        }

    private fun requestedTransfer(fee: Fee) =
        Transfer.request(
            id = TransferId(UUID.fromString("f3a9b1c2-4d5e-4f60-8a71-b2c3d4e5f607")),
            sender = CustomerId(UUID.fromString("6d2a9f31-4c8e-4b07-9e15-3a7c0d8b2f64")),
            from = AccountId(UUID.fromString("0b6f3c2a-8e41-4d5b-9a7f-1c2d3e4f5a6b")),
            to = AccountId(UUID.fromString("7c1d9e8f-2a3b-4c5d-8e6f-7a8b9c0d1e2f")),
            amount = Money(5000, Currency.EUR),
            fee = fee,
            at = Instant.parse("2026-12-31T08:58:00.123456Z"),
        )

    private companion object {
        val AT: Instant = Instant.parse("2026-12-31T10:00:00.654321Z")
    }
}
