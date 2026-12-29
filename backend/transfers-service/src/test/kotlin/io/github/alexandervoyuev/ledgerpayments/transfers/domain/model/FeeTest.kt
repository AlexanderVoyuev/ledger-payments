package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class FeeTest {
    /** Send-transfer.md Rule 4, Q7. */
    @ParameterizedTest(name = "sends {1} of {0}: fee {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "5050 | 5000 | 50",
            // the whole balance, but it is more than the fee
            "5000 | 5000 | 50",
            "51   | 51   | 50",
            // at most the fee, all of it and a part of it
            "50   | 50   | 0",
            "49   | 49   | 0",
            "30   | 30   | 0",
            "30   | 20   | 50",
        ],
    )
    fun isChargedUnlessTheTransferSendsAllOfABalanceOfAtMostTheFee(
        balanceMinor: Long,
        amountMinor: Long,
        feeMinor: Long,
    ) {
        val charged = Fee(50).chargedFor(Money(amountMinor, Currency.EUR), Money(balanceMinor, Currency.EUR))

        charged shouldBe Fee(feeMinor)
    }
}
