package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRequestRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Takes in a new transfer: its key is claimed and the transfer stored, both or neither. A class of its own, because
 * [SendTransferService] asks the ledger, and no transaction may be open then.
 */
@Service
internal class TransferIntake(
    private val requests: TransferRequestRepository,
    private val transfers: TransferRepository,
) {
    /** @return false when the key belongs to an earlier request. Then nothing is stored. */
    @Transactional
    fun store(
        transfer: Transfer,
        key: String,
    ): Boolean {
        val claimed = requests.claim(TransferRequest(transfer.sender, key, transfer.id, transfer.createdAt))
        if (claimed) transfers.add(transfer)
        return claimed
    }
}
