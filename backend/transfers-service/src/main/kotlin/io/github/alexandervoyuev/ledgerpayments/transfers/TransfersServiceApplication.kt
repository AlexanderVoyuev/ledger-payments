package io.github.alexandervoyuev.ledgerpayments.transfers

import io.github.alexandervoyuev.ledgerpayments.transfers.application.service.LedgerWait
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Fee
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock
import java.time.Duration

@SpringBootApplication
class TransfersServiceApplication {
    @Bean
    @ConditionalOnMissingBean
    fun systemClock(): Clock = Clock.systemUTC()

    @Bean
    fun transferFee(
        @Value("\${transfer.fee-minor}") minor: Long,
    ) = Fee(minor)

    @Bean
    fun ledgerWait(
        @Value("\${transfer.ledger-wait.at-most}") atMost: Duration,
        @Value("\${transfer.ledger-wait.look-every}") lookEvery: Duration,
    ) = LedgerWait(atMost, lookEvery)
}

fun main(args: Array<String>) {
    runApplication<TransfersServiceApplication>(*args)
}
