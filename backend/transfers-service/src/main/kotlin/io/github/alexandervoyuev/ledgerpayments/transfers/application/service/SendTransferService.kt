package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountNotFoundException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Not `@Transactional`, on purpose: the ledger is asked between the two writes, and no transaction may stay open while
 * it is (ADR 7). A crash in between leaves the transfer REQUESTED, for the recovery job.
 */
@Service
internal class SendTransferService(
    private val ledger: LedgerClient,
    private val requests: TransferRequestRepository,
    private val transfers: TransferRepository,
    private val intake: TransferIntake,
    private val fee: Fee,
    private val wait: LedgerWait,
    private val clock: Clock,
) : SendTransferUseCase {
    override fun send(command: SendTransferCommand): SendTransferResult {
        val request = request(command)
        // The key comes before the ledger, so a repeat is answered while the ledger is down (send-transfer.md Q13).
        return findRepeated(command, request.createdAt)
            ?: ledger.answeringWithin(wait.atMost) { sendNew(request, command) }
    }

    /**
     * A retry can arrive while the first request is still being booked, and both get the same answer. So it looks again
     * until the transfer is finished, but not for ever: a crash leaves it REQUESTED (Q17).
     */
    private fun findRepeated(
        command: SendTransferCommand,
        now: Instant,
    ): SendTransferResult.Replayed? {
        var transfer = findTransfer(command, now)
        while (transfer != null && isBeingBooked(transfer)) {
            Thread.sleep(wait.lookEvery)
            transfer = findTransfer(command, now)
        }
        return transfer?.let(SendTransferResult::Replayed)
    }

    private fun findTransfer(
        command: SendTransferCommand,
        now: Instant,
    ): Transfer? =
        requests
            .findTransfer(command.sender, command.key, now)
            ?.answerRepeat(command.from, command.to, command.amount)

    private fun isBeingBooked(transfer: Transfer) =
        transfer.state == TransferState.Requested &&
            clock.instant() < transfer.createdAt + wait.atMost

    private fun sendNew(
        request: Transfer,
        command: SendTransferCommand,
    ): SendTransferResult {
        val requested = checkedAndCharged(request)
        if (intake.store(requested, command.key)) return SendTransferResult.Sent(book(requested))
        // The same key came twice at once, and the other request claimed it first.
        return checkNotNull(findRepeated(command, request.createdAt)) { "The key is taken, but its transfer is gone" }
    }

    /** Asks the ledger whose the accounts are, and decides the fee and where it goes. */
    private fun checkedAndCharged(request: Transfer): Transfer {
        val from = ledger.findCustomerAccount(request.from)
        if (from?.owner != request.sender) throw AccountNotFoundException(request.from)
        // Only that it is a customer's: whether it is open and in this currency is decided by the booking (Rule 2).
        ledger.findCustomerAccount(request.to) ?: throw AccountNotFoundException(request.to)
        return request.charged(
            fee.chargedFor(request.amount, from.availableBalance),
            ledger.findFeeAccounts(request.amount.currency),
        )
    }

    private fun book(requested: Transfer): Transfer {
        val answered = requested.answeredWith(ledger.book(requested))
        transfers.update(answered)
        return answered
    }

    private fun request(command: SendTransferCommand) =
        Transfer.request(
            id = TransferId(UUID.randomUUID()),
            sender = command.sender,
            from = command.from,
            to = command.to,
            amount = command.amount,
            fee = fee,
            // As precise as the database keeps it, so the answer now and a later look-up show the same time.
            at = clock.instant().truncatedTo(ChronoUnit.MICROS),
        )
}
