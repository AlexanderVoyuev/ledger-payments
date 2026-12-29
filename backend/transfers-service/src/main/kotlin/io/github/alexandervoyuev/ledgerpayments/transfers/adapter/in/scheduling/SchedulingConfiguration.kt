package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.scheduling

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

@Configuration(proxyBeanMethods = false)
@EnableScheduling
internal class SchedulingConfiguration
