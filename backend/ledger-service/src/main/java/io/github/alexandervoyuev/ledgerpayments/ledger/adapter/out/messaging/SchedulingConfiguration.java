package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Runs the relay, its alert, the cleanup and the topic's setup on their schedules. Apart from the application class, so
 * that a slice test calls them itself.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfiguration {
}
