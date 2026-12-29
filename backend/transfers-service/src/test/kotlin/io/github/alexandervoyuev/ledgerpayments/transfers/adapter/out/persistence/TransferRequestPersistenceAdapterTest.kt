package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.records.TransferRequestRecord
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER_REQUEST
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRequest
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@JooqTest
@Import(
    TestcontainersConfiguration::class,
    TransferRequestPersistenceAdapter::class,
    TransferPersistenceAdapter::class,
)
internal class TransferRequestPersistenceAdapterTest(
    @Autowired private val requests: TransferRequestPersistenceAdapter,
    @Autowired private val transfers: TransferPersistenceAdapter,
    @Autowired private val jooq: DSLContext,
    @Autowired private val transactions: TransactionTemplate,
) {
    /** Before every row, Anna's request with K1 created transfer T1. Each row is another request, for transfer T2. */
    @ParameterizedTest(name = "{0}, {1}, {2} later: the key belongs to {3}")
    @CsvSource(
        "Anna, K1, PT0S,              T1",
        "Anna, K1, PT23H59M59.999999S, T1",
        "Anna, K1, PT24H,             T2",
        "Anna, K2, PT0S,              T2",
        "John, K1, PT0S,              T2",
    )
    fun letsOnlyTheFirstRequestClaimACustomersKeyFor24Hours(
        customer: String,
        key: String,
        later: Duration,
        owner: String,
    ) {
        val anna = CustomerId(UUID.randomUUID())
        val sender = if (customer == "Anna") anna else CustomerId(UUID.randomUUID())
        val t1 = TransferId(UUID.randomUUID())
        val t2 = TransferId(UUID.randomUUID())
        requests.claim(TransferRequest(anna, "K1", t1, NINE)) shouldBe true

        val claimed = requests.claim(TransferRequest(sender, key, t2, NINE + later))

        claimed shouldBe (owner == "T2")
        stored(sender, key) shouldBe
            when (owner) {
                "T1" -> TransferRequestRecord(sender.value, key, t1.value, NINE)
                "T2" -> TransferRequestRecord(sender.value, key, t2.value, NINE + later)
                else -> error(owner)
            }
    }

    /**
     * Each request has a transaction of its own, as in the service, and all of them are open before the first claim.
     * There are 8, because each one holds a connection, and the pool has 10.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun letsOnlyOneOfSimultaneousRequestsClaimAForgottenKey() {
        val anna = CustomerId(UUID.randomUUID())
        requests.claim(TransferRequest(anna, "K1", storedTransferOf(anna, "completed").id, NINE)) shouldBe true
        val sameMoment = CyclicBarrier(8)
        val claimAndStore =
            Callable {
                transactions.execute {
                    val transfer = requestedBy(anna)
                    sameMoment.await(10, TimeUnit.SECONDS)
                    val claimed = requests.claim(TransferRequest(anna, "K1", transfer.id, NINE + Duration.ofHours(24)))
                    if (claimed) transfers.add(transfer)
                    transfer.id.takeIf { claimed }
                }
            }

        val claimedBy =
            Executors.newVirtualThreadPerTaskExecutor().use { clients ->
                clients.invokeAll(List(8) { claimAndStore }).mapNotNull { it.get(30, TimeUnit.SECONDS) }
            }

        claimedBy shouldBe listOf(TransferId(checkNotNull(stored(anna, "K1")).transferId))
        jooq.fetchCount(TRANSFER, TRANSFER.SENDER_ID.eq(anna.value)) shouldBe 2
    }

    /** Anna's request with K1 created a transfer, and this became of it. Then someone sends a key. */
    @ParameterizedTest(name = "{3}; {0}, {1}, {2} later: {4}")
    @CsvSource(
        "Anna, K1, PT0S,               requested,           found",
        "Anna, K1, PT0S,               pending,             found",
        "Anna, K1, PT0S,               completed,           found",
        "Anna, K1, PT0S,               insufficient funds,  found",
        "Anna, K1, PT0S,               account closed,      found",
        "Anna, K1, PT0S,               currency mismatch,   found",
        "Anna, K1, PT23H59M59.999999S, completed,           found",
        "Anna, K1, PT24H,              completed,           nothing",
        "Anna, K2, PT0S,               completed,           nothing",
        "John, K1, PT0S,               completed,           nothing",
    )
    fun findsTheTransferThatARememberedKeyCreated(
        customer: String,
        key: String,
        later: Duration,
        became: String,
        outcome: String,
    ) {
        val anna = CustomerId(UUID.randomUUID())
        val sender = if (customer == "Anna") anna else CustomerId(UUID.randomUUID())
        val transfer = storedTransferOf(anna, became)
        requests.claim(TransferRequest(anna, "K1", transfer.id, NINE)) shouldBe true

        val found = requests.findTransfer(sender, key, NINE + later)

        found shouldBe if (outcome == "found") transfer else null
    }

    private fun storedTransferOf(
        sender: CustomerId,
        became: String,
    ): Transfer {
        val requested = requestedBy(sender)
        transfers.add(requested)
        val now =
            when (became) {
                "requested" -> return requested
                "pending" -> requested.awaitLedger()
                "completed" -> requested.complete()
                "insufficient funds" -> requested.reject(TransferRejection.InsufficientFunds)
                "account closed" -> requested.reject(TransferRejection.AccountClosed)
                "currency mismatch" -> requested.reject(TransferRejection.CurrencyMismatch)
                else -> error(became)
            }
        transfers.update(now)
        return now
    }

    private fun requestedBy(sender: CustomerId) =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = sender,
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.USD),
                fee = Fee(50),
                at = NINE,
            ).charged(Fee(50), listOf(AccountId(UUID.randomUUID())))

    private fun stored(
        customer: CustomerId,
        key: String,
    ): TransferRequestRecord? =
        jooq.fetchOne(
            TRANSFER_REQUEST,
            TRANSFER_REQUEST.CUSTOMER_ID.eq(customer.value).and(TRANSFER_REQUEST.IDEMPOTENCY_KEY.eq(key)),
        )

    private companion object {
        val NINE: Instant = Instant.parse("2026-12-29T09:00:00.123456Z")
    }
}
