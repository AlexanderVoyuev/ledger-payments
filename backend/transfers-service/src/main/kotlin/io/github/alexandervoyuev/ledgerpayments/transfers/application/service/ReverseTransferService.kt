package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Not `@Transactional`, on purpose: the ledger is asked between the two writes, and no transaction may stay open while
 * it is (ADR 7). A crash in between leaves the reversal pending.
 */
@Service
internal class ReverseTransferService(
    private val transfers: TransferRepository,
    private val requests: ReversalRequestRepository,
    private val intake: ReversalIntake,
    private val ledger: LedgerClient,
    private val outcome: ReversalOutcome,
    private val wait: LedgerWait,
    private val clock: Clock,
) : ReverseTransferUseCase {
    override fun reverse(command: ReverseTransferCommand): ReverseTransferResult {
        val reversal = request(command)
        // The key comes first, because a repeat finds its transfer reversed already (Rule 5).
        return findRepeated(command, reversal.requestedAt)
            ?: transfers.findById(command.transfer)?.let { reverseNew(it, command, reversal) }
            ?: ReverseTransferResult.NotFound
    }

    /**
     * A retry can arrive while the first request is still being answered, and both get the same answer. So it looks
     * again until the reversal is decided, but only for as long as the first request may wait for the ledger (Q11).
     */
    private fun findRepeated(
        command: ReverseTransferCommand,
        now: Instant,
    ): ReverseTransferResult? {
        var first = findReversal(command, now)
        while (first != null && isBeingAnswered(first)) {
            Thread.sleep(wait.lookEvery)
            first = findReversal(command, now)
        }
        return first?.let(::answerAgain)
    }

    private fun findReversal(
        command: ReverseTransferCommand,
        now: Instant,
    ): Reversal? =
        requests
            .findReversal(command.officer, command.key, now)
            ?.answerRepeat(command.transfer, command.reason)

    private fun isBeingAnswered(reversal: Reversal) =
        reversal.state == ReversalState.Pending &&
            clock.instant() < reversal.requestedAt + wait.atMost

    private fun answerAgain(first: Reversal): ReverseTransferResult =
        when (val state = first.state) {
            is ReversalState.Refused -> {
                ReverseTransferResult.Refused(state.reason, repeated = true)
            }

            ReversalState.Pending, ReversalState.Done -> {
                ReverseTransferResult.Asked(transferOf(first), repeated = true)
            }
        }

    private fun reverseNew(
        transfer: Transfer,
        command: ReverseTransferCommand,
        reversal: Reversal,
    ): ReverseTransferResult {
        if (!transfer.isReversible) {
            // Perhaps the first request with this key has reversed it since the key was looked up (Q11).
            return findRepeated(command, reversal.requestedAt) ?: ReverseTransferResult.NotReversible
        }
        return when (intake.store(reversal, command.key)) {
            ReversalIntakeResult.Stored -> {
                askLedger(transfer, reversal)
            }

            // Another reversal of it is under way, or was done since the transfer was read (Rules 5 and 6).
            ReversalIntakeResult.AnotherReversal -> {
                ReverseTransferResult.NotReversible
            }

            // The same key came twice at once, and the other request claimed it first.
            ReversalIntakeResult.KeyTaken -> {
                val repeated = findRepeated(command, reversal.requestedAt)
                checkNotNull(repeated) { "The key is taken, but its reversal is gone" }
            }
        }
    }

    private fun askLedger(
        transfer: Transfer,
        reversal: Reversal,
    ): ReverseTransferResult {
        val answer = ledger.answeringWithin(wait.atMost) { ledger.reverse(transfer.id) }
        return when (val state = outcome.decide(reversal, transfer, answer).state) {
            ReversalState.Pending -> ReverseTransferResult.Asked(transfer)
            ReversalState.Done -> ReverseTransferResult.Asked(transferOf(reversal))
            is ReversalState.Refused -> ReverseTransferResult.Refused(state.reason)
        }
    }

    /** As it is now, with the time that was stored if it is reversed. */
    private fun transferOf(reversal: Reversal) =
        checkNotNull(transfers.findById(reversal.transfer)) { "A reversal without its transfer" }

    private fun request(command: ReverseTransferCommand) =
        Reversal.request(
            id = ReversalId(UUID.randomUUID()),
            transfer = command.transfer,
            officer = command.officer,
            reason = command.reason,
            // As precise as the database keeps it, as for a transfer.
            at = clock.instant().truncatedTo(ChronoUnit.MICROS),
        )
}
