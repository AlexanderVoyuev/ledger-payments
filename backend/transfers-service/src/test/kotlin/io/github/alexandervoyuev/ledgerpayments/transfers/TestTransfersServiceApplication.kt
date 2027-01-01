package io.github.alexandervoyuev.ledgerpayments.transfers

import org.springframework.boot.fromApplication
import org.springframework.boot.with

fun main(args: Array<String>) {
    fromApplication<TransfersServiceApplication>()
        .with(TestcontainersConfiguration::class, KafkaTestcontainersConfiguration::class)
        .run(*args)
}
