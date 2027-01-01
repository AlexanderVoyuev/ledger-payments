package io.github.alexandervoyuev.ledgerpayments.transfers.application.service

import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`out`.TransferRepository
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class GetTransferServiceTest {
    /** John gets the same answer for Anna's transfer as for a missing one (send-transfer.md Rule 7, Q11). */
    @Test
    fun showsATransferOnlyToItsSender() {
        val anna = CustomerId(UUID.randomUUID())
        val john = CustomerId(UUID.randomUUID())
        val annas =
            Transfer.request(
                id = TransferId(UUID.randomUUID()),
                sender = anna,
                from = AccountId(UUID.randomUUID()),
                to = AccountId(UUID.randomUUID()),
                amount = Money(5000, Currency.EUR),
                fee = Fee(50),
                at = Instant.parse("2026-12-29T09:00:00Z"),
            )
        val service = GetTransferService(Stored(annas))

        service.get(annas.id, anna) shouldBe annas
        service.get(annas.id, john) shouldBe null
        service.get(TransferId(UUID.randomUUID()), john) shouldBe null
    }

    private class Stored(
        private val transfer: Transfer,
    ) : TransferRepository {
        override fun findById(id: TransferId) = transfer.takeIf { it.id == id }

        override fun add(transfer: Transfer) = error("Looking stores nothing")

        override fun update(transfer: Transfer) = error("Looking changes nothing")

        override fun findForUpdate(id: TransferId) = error("Looking changes nothing")
    }
}
