package io.github.alexandervoyuev.ledgerpayments.transfers

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.scheduling.config.FixedRateTask
import org.springframework.scheduling.config.ScheduledTaskHolder
import java.time.Duration

@Import(TestcontainersConfiguration::class, KafkaTestcontainersConfiguration::class)
@SpringBootTest
class TransfersServiceApplicationTests(
    @Autowired private val scheduled: ScheduledTaskHolder,
) {
    @Test
    fun contextLoads() = Unit

    /** At a fixed rate, or a recovery job that waits for the ledger would delay the alert (send-transfer.md Q10). */
    @Test
    fun checksForLateTransfersEveryMinuteWhateverTheRecoveryJobDoes() {
        val alert = scheduled.scheduledTasks.map { it.task }.single { "checkForLateTransfers" in it.toString() }

        alert.shouldBeInstanceOf<FixedRateTask>().intervalDuration shouldBe Duration.ofMinutes(1)
    }
}
