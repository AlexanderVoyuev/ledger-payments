package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.TransferWithReversals
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.ReversalRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class GetTransferAsOfficerServiceTest {
    /**
     * Whoever sent it (reverse-transfer.md Rule 1, Q1). A customer never gets the reversals: what GetTransferUseCase
     * returns has no place for them (Q8).
     */
    @Test
    fun showsAnyTransferWithItsOwnReversals() {
        val annas = completedTransfer()
        val marys = completedTransfer()
        val reversalOfAnnas =
            Reversal.request(
                id = ReversalId(UUID.randomUUID()),
                transfer = annas.id,
                officer = OfficerId(UUID.randomUUID()),
                reason = "Sent twice by mistake, customer called",
                at = Instant.parse("2026-12-30T09:00:00Z"),
            )
        val service = GetTransferAsOfficerService(Stored(annas, marys), StoredReversals(reversalOfAnnas))

        service.get(annas.id) shouldBe TransferWithReversals(annas, listOf(reversalOfAnnas))
        service.get(marys.id) shouldBe TransferWithReversals(marys, emptyList())
        service.get(TransferId(UUID.randomUUID())) shouldBe null
    }

    private fun completedTransfer() =
        Transfer
            .request(
                id = TransferId(UUID.randomUUID()),
                sender = CustomerId(UUID.randomUUID()),
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-28T09:00:00Z"),
            ).complete()

    private class Stored(
        private vararg val transfers: Transfer,
    ) : TransferRepository {
        override fun findById(id: TransferId) = transfers.find { it.id == id }

        override fun add(transfer: Transfer) = error("Looking stores nothing")

        override fun update(transfer: Transfer) = error("Looking changes nothing")

        override fun findForUpdate(id: TransferId) = error("Looking changes nothing")
    }

    private class StoredReversals(
        private vararg val reversals: Reversal,
    ) : ReversalRepository {
        override fun findForUpdate(id: ReversalId) = error("Looking a transfer up decides no reversal")

        override fun findByTransfer(transfer: TransferId) = reversals.filter { it.transfer == transfer }

        override fun add(reversal: Reversal) = error("Looking stores nothing")

        override fun update(reversal: Reversal) = error("Looking changes nothing")
    }
}
