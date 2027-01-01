package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging.OutboxWriter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.ReversalPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.TransferPersistenceAdapter
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.TransferWithReversals
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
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
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@JooqTest
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@Import(
    TestcontainersConfiguration::class,
    TransferPersistenceAdapter::class,
    ReversalPersistenceAdapter::class,
    OutboxWriter::class,
    ReversalOutcome::class,
    GetTransferAsOfficerService::class,
)
// Only what is committed can reach a look-up that is under way.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
internal class GetTransferAsOfficerSnapshotTest(
    @Autowired private val lookUp: GetTransferAsOfficerService,
    @Autowired private val outcome: ReversalOutcome,
    @Autowired private val transfers: TransferRepository,
    @Autowired private val reversals: ReversalRepository,
    @Autowired private val firstRead: FirstRead,
) {
    /** Never a reversal that is done beside a transfer that is still completed (reverse-transfer.md Q9). */
    @Test
    fun showsOneMomentWhileTheReversalIsBeingFinished() {
        val requested = requestedTransfer()
        val completed = requested.complete()
        val pending = reversalOf(completed)
        transfers.add(requested)
        transfers.update(completed)
        reversals.add(pending)

        firstRead.isFollowedBy { outcome.store(pending.complete(), completed, BOOKED_AT) }

        lookUp.get(completed.id) shouldBe TransferWithReversals(completed, listOf(pending))
        // It was finished during that look-up, so the next one shows both changes.
        lookUp.get(completed.id) shouldBe
            TransferWithReversals(completed.reverse(BOOKED_AT), listOf(pending.complete()))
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

    /** Lets something happen right after the first of the two reads, whichever that is, and waits until it is done. */
    class FirstRead {
        private var next: (() -> Unit)? = null

        fun isFollowedBy(action: () -> Unit) {
            next = action
        }

        fun done() {
            val action = next ?: return
            next = null
            // Another thread, so that it has a transaction of its own.
            CompletableFuture.runAsync(action).get(10, TimeUnit.SECONDS)
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class InterruptedReads {
        @Bean
        fun firstRead() = FirstRead()

        @Bean
        @Primary
        fun interruptedTransfers(
            stored: TransferPersistenceAdapter,
            firstRead: FirstRead,
        ): TransferRepository =
            object : TransferRepository by stored {
                override fun findById(id: TransferId) = stored.findById(id).also { firstRead.done() }
            }

        @Bean
        @Primary
        fun interruptedReversals(
            stored: ReversalPersistenceAdapter,
            firstRead: FirstRead,
        ): ReversalRepository =
            object : ReversalRepository by stored {
                override fun findByTransfer(transfer: TransferId) =
                    stored.findByTransfer(transfer).also { firstRead.done() }
            }
    }

    private companion object {
        val BOOKED_AT: Instant = Instant.parse("2026-12-30T09:00:01Z")
    }
}
