package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.TransferRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.util.UUID

@JooqTest
@Import(TestcontainersConfiguration::class, TransferPersistenceAdapter::class)
internal class TransferPersistenceAdapterTest(
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val jooq: DSLContext,
) {
    private val feeAccount = AccountId(UUID.randomUUID())
    private val requested =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-28T09:00:00.123456Z"),
            ).charged(Fee(50), listOf(feeAccount))

    @Test
    fun storesATransfer() {
        transfers.add(requested)

        stored() shouldBe
            TransferRecord(
                id = requested.id.value,
                senderId = requested.sender.value,
                fromAccountId = requested.from.value,
                toAccountId = requested.to.value,
                amountMinor = 5000,
                currency = "EUR",
                state = "REQUESTED",
                rejectionReason = null,
                createdAt = Instant.parse("2026-12-28T09:00:00.123456Z"),
                feeMinor = 50,
                feeAccountId = feeAccount.value,
            )
    }

    @Test
    fun storesWhatBecameOfIt() {
        transfers.add(requested)

        transfers.update(requested.awaitLedger())
        stored().state shouldBe "PENDING"

        transfers.update(requested.awaitLedger().reject(TransferRejection.InsufficientFunds))
        stored().state shouldBe "REJECTED"
        stored().rejectionReason shouldBe "INSUFFICIENT_FUNDS"
    }

    /** Then it is shown to the sender (reverse-transfer.md Q13). */
    @Test
    fun storesWhenItWasReversed() {
        val bookedAt = Instant.parse("2026-12-30T09:00:01.123456Z")
        val reversed = requested.complete().reverse(bookedAt)
        transfers.add(requested)
        transfers.update(requested.complete())

        transfers.update(reversed)

        stored().state shouldBe "REVERSED"
        stored().reversedAt shouldBe bookedAt
        transfers.findById(requested.id) shouldBe reversed
    }

    /** A late answer must not overwrite an outcome that is already stored (ADR 7). */
    @Test
    fun neverChangesADecidedTransfer() {
        transfers.add(requested)
        transfers.update(requested.complete())

        shouldThrow<IllegalStateException> { transfers.update(requested.awaitLedger()) }

        stored().state shouldBe "COMPLETED"
    }

    /** With its fee, its account and its reason, whatever became of it (send-transfer.md Rule 7). */
    @Test
    fun findsEachTransferAsItIsNow() {
        val inEveryState =
            listOf<(Transfer) -> Transfer>(
                { it },
                Transfer::awaitLedger,
                Transfer::complete,
                { it.reject(TransferRejection.AccountClosed) },
            ).map { outcome ->
                val another = requested.copy(id = TransferId(UUID.randomUUID()))
                transfers.add(another)
                outcome(another).also { if (it != another) transfers.update(it) }
            }

        inEveryState.map { transfers.findById(it.id) } shouldBe inEveryState
        transfers.findById(TransferId(UUID.randomUUID())) shouldBe null
    }

    /** The database is the last line of defence, whatever the code above it does. */
    @ParameterizedTest
    @CsvSource(
        "amount_minor = 0, transfer_moves_money",
        "amount_minor = -1, transfer_moves_money",
        "fee_minor = -1, transfer_fee_not_negative",
        "fee_account_id = NULL, transfer_fee_has_account",
        "to_account_id = from_account_id, transfer_between_two_accounts",
        "state = 'LOST', transfer_state_known",
        "state = 'REJECTED', transfer_reason_only_when_rejected",
        "rejection_reason = 'ACCOUNT_CLOSED', transfer_reason_only_when_rejected",
        "state = 'REVERSED', transfer_reversed_at_only_when_reversed",
        "reversed_at = now(), transfer_reversed_at_only_when_reversed",
        quoteCharacter = '"',
    )
    fun theDatabaseRefusesAnImpossibleTransfer(
        change: String,
        safeguard: String,
    ) {
        transfers.add(requested)

        shouldThrow<DataIntegrityViolationException> { jooq.execute("UPDATE transfer SET $change") }
            .message shouldContain safeguard
    }

    private fun stored(): TransferRecord = jooq.fetchOne(TRANSFER, TRANSFER.ID.eq(requested.id.value)).shouldNotBeNull()
}
