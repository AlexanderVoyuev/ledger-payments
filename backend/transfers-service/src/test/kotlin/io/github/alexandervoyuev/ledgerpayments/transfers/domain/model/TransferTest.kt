package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

class TransferTest {
    private val requested =
        Transfer.request(
            id = TransferId(UUID.randomUUID()),
            sender = CustomerId(UUID.randomUUID()),
            from = AccountId(UUID.randomUUID()),
            to = AccountId(UUID.randomUUID()),
            amount = Money(5000, Currency.EUR),
            fee = Fee(50),
            at = Instant.parse("2026-12-28T09:00:00Z"),
        )

    @Test
    fun startsAsRequestedAndIsDecidedOrPending() {
        requested.state shouldBe TransferState.Requested
        requested.complete().state shouldBe TransferState.Completed
        requested.reject(TransferRejection.AccountClosed).state shouldBe
            TransferState.Rejected(TransferRejection.AccountClosed)
        requested.awaitLedger().state shouldBe TransferState.Pending
    }

    @Test
    fun isDecidedLaterWhenItWasPending() {
        val pending = requested.awaitLedger()

        pending.complete().state shouldBe TransferState.Completed
        pending.reject(TransferRejection.InsufficientFunds).state shouldBe
            TransferState.Rejected(TransferRejection.InsufficientFunds)
    }

    @Test
    fun isDecidedOnce() {
        val completed = requested.complete()
        val rejected = requested.reject(TransferRejection.AccountClosed)

        shouldThrowExactly<IllegalStateException> { completed.reject(TransferRejection.AccountClosed) }
        shouldThrowExactly<IllegalStateException> { completed.awaitLedger() }
        shouldThrowExactly<IllegalStateException> { rejected.complete() }
    }

    /** Before that no money has moved for certain, so there is nothing to give back (reverse-transfer.md Rule 2). */
    @Test
    fun isReversedOnlyAfterItWasCompleted() {
        val bookedAt = Instant.parse("2026-12-30T09:00:01Z")

        requested.complete().reverse(bookedAt) shouldBe requested.copy(state = TransferState.Reversed(bookedAt))

        shouldThrowExactly<IllegalStateException> { requested.reverse(bookedAt) }
        shouldThrowExactly<IllegalStateException> { requested.awaitLedger().reverse(bookedAt) }
    }

    /** The last amount is the largest a request can hold: adding the fee to it must not wrap around below zero. */
    @ParameterizedTest
    @ValueSource(longs = [0, -1, Long.MIN_VALUE, 99_999_951, Long.MAX_VALUE])
    fun cannotExistWithAnAmountOutsideTheLimits(minor: Long) {
        shouldThrowExactly<InvalidTransferException> { requested.copy(amount = Money(minor, Currency.EUR)) }
    }

    @Test
    fun debitsAtMostTheLimitWhateverTheFeeIs() {
        val dearer = requested.copy(fee = Fee(100))

        dearer.copy(amount = Money(99_999_900, Currency.EUR)).amount.minor shouldBe 99_999_900
        shouldThrowExactly<InvalidTransferException> { dearer.copy(amount = Money(99_999_901, Currency.EUR)) }
    }

    /** Whatever became of it since: a repeat gets the transfer as it is now (send-transfer.md Rule 5, Q9). */
    @Test
    fun answersOnlyARepeatOfItsOwnRequest() {
        val completed = requested.complete()
        val (_, _, from, to, amount) = completed

        completed.answerRepeat(from, to, amount) shouldBe completed

        val another = AccountId(UUID.randomUUID())
        val otherRequests =
            listOf(
                Triple(from, to, Money(2000, Currency.EUR)),
                Triple(from, to, Money(5000, Currency.USD)),
                Triple(from, another, amount),
                Triple(another, to, amount),
            )
        otherRequests.forEach { (otherFrom, otherTo, otherAmount) ->
            shouldThrowExactly<IdempotencyKeyReusedException> {
                completed.answerRepeat(otherFrom, otherTo, otherAmount)
            }.message shouldBe "This Idempotency-Key was already used for another request"
        }
    }
}
