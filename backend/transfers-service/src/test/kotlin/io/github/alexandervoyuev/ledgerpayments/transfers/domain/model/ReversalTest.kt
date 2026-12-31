package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Instant
import java.util.UUID

class ReversalTest {
    private val requested =
        Reversal.request(
            id = ReversalId(UUID.randomUUID()),
            transfer = TransferId(UUID.randomUUID()),
            officer = OfficerId(UUID.randomUUID()),
            reason = "Sent twice by mistake, customer called",
            at = Instant.parse("2026-12-30T09:00:00Z"),
        )

    /** At most 500 characters, as a reader counts them: an emoji is one, although Kotlin counts two (Rule 7, Q7). */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource(
        "one letter,     accepted",
        "500 letters,    accepted",
        "500 emojis,     accepted",
        "501 letters,    refused",
        "501 emojis,     refused",
        "empty,          refused",
        "spaces,         refused",
        "a line break,   refused",
    )
    fun needsAReasonOfAtMost500Characters(
        given: String,
        outcome: String,
    ) {
        val reason =
            when (given) {
                "one letter" -> "r"
                "500 letters" -> "r".repeat(500)
                "500 emojis" -> "😀".repeat(500)
                "501 letters" -> "r".repeat(501)
                "501 emojis" -> "😀".repeat(501)
                "empty" -> ""
                "spaces" -> "   "
                "a line break" -> "\n"
                else -> error(given)
            }
        val ask = { requested.copy(reason = reason) }

        if (outcome == "accepted") {
            ask().reason shouldBe reason
        } else {
            shouldThrowExactly<InvalidReversalException>(ask).message shouldBe
                "A reversal needs a reason of 1 to 500 characters, not only spaces"
        }
    }

    /** The database cannot store one, so without this check the officer would not learn what is wrong (Rule 7). */
    @Test
    fun refusesAReasonWithANulCharacter() {
        shouldThrowExactly<InvalidReversalException> { requested.copy(reason = "Sent\u0000 twice") }.message shouldBe
            "The reason of a reversal cannot contain a NUL character"
    }

    /** Trying again after a refusal is a new reversal (reverse-transfer.md Rule 4, Q5). */
    @Test
    fun isDecidedOnce() {
        val done = requested.complete()
        val refused = requested.refuse(ReversalRefusal.InsufficientFunds)

        done shouldBe requested.copy(state = ReversalState.Done)
        refused shouldBe requested.copy(state = ReversalState.Refused(ReversalRefusal.InsufficientFunds))
        shouldThrowExactly<IllegalStateException> { refused.complete() }
        shouldThrowExactly<IllegalStateException> { done.refuse(ReversalRefusal.InsufficientFunds) }
    }
}
