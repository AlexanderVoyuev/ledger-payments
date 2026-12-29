package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.RecoverTransfersUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.LedgerClient
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.UnfinishedTransferRepository
import org.springframework.stereotype.Service
import java.time.Clock

/**
 * Not `@Transactional`, on purpose: taking a transfer must be committed before the ledger is asked, and no transaction
 * may stay open while it is (ADR 7).
 */
@Service
internal class RecoverTransfersService(
    private val unfinished: UnfinishedTransferRepository,
    private val ledger: LedgerClient,
    private val transfers: TransferRepository,
    private val clock: Clock,
) : RecoverTransfersUseCase {
    override fun recoverDue() {
        // The clock is read for every transfer: its pause starts when it is taken, however long the others took.
        generateSequence { unfinished.takeNextDue(clock.instant()) }
            .forEach { transfers.update(it.answeredWith(ledger.book(it))) }
    }
}
