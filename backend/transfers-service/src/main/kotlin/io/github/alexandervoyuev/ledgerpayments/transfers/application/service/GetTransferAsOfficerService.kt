package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferAsOfficerUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.TransferWithReversals
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional

@Service
internal class GetTransferAsOfficerService(
    private val transfers: TransferRepository,
    private val reversals: ReversalRepository,
) : GetTransferAsOfficerUseCase {
    /** Both reads see the same moment, even while the reversal is being finished (reverse-transfer.md Q9). */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun get(id: TransferId): TransferWithReversals? =
        transfers.findById(id)?.let { TransferWithReversals(it, reversals.findByTransfer(id)) }
}
