package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
internal class GetTransferService(
    private val transfers: TransferRepository,
) : GetTransferUseCase {
    @Transactional(readOnly = true)
    override fun get(
        id: TransferId,
        customer: CustomerId,
    ): Transfer? = transfers.findById(id)?.takeIf { it.sender == customer }
}
