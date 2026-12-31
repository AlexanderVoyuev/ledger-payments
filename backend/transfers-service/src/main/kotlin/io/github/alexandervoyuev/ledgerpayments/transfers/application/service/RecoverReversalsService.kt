package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.RecoverReversalsUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import org.springframework.stereotype.Service
import java.time.Clock

/** Not `@Transactional`, on purpose, as [RecoverTransfersService] is not. */
@Service
internal class RecoverReversalsService(
    private val unfinished: UnfinishedReversalRepository,
    private val ledger: LedgerClient,
    private val transfers: TransferRepository,
    private val outcome: ReversalOutcome,
    private val clock: Clock,
) : RecoverReversalsUseCase {
    override fun recoverDue() {
        // The clock is read for every reversal, as for every transfer.
        generateSequence { unfinished.takeNextDue(clock.instant()) }.forEach(::askAgain)
    }

    private fun askAgain(reversal: Reversal) {
        val transfer = checkNotNull(transfers.findById(reversal.transfer)) { "A reversal without its transfer" }
        outcome.decide(reversal, transfer, ledger.reverse(reversal.transfer))
    }
}
