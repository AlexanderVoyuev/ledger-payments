package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.TRANSFER
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import org.jooq.DSLContext
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.noCondition
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

/**
 * Tells a bank officer about transfers that the ledger has not answered for in an hour (send-transfer.md Q10). Each
 * transfer raises it once, so one that stays stuck does not hide the next. After a restart, all of them raise it again.
 */
@Component
internal class UnfinishedTransferAlert(
    private val jooq: DSLContext,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Transfers created until then have raised the alert. */
    @Volatile
    private var alertedUntil: Instant? = null

    /**
     * At a fixed rate, never with a fixed delay: Spring runs all fixed-delay tasks on one thread, and the recovery job
     * holds it while the ledger does not answer, which is when this alert is needed.
     */
    @Scheduled(fixedRate = 60_000)
    fun checkForLateTransfers() {
        val lateSince = clock.instant() - RecoverySchedule.ALERT_AFTER
        val total = count().over()
        jooq
            .select(TRANSFER.ID, total)
            .from(TRANSFER)
            .where(TRANSFER.STATE.`in`(nameOf(TransferState.Requested), nameOf(TransferState.Pending)))
            .and(TRANSFER.CREATED_AT.le(lateSince))
            .and(alertedUntil?.let(TRANSFER.CREATED_AT::gt) ?: noCondition())
            .orderBy(TRANSFER.CREATED_AT)
            .limit(MOST_NAMED)
            .fetch()
            .takeIf { it.isNotEmpty }
            ?.let { late ->
                log.error(
                    "Transfers without an answer from the ledger for {} minutes: {}, oldest first: {}",
                    RecoverySchedule.ALERT_AFTER.toMinutes(),
                    late.first()[total],
                    late.map { it[TRANSFER.ID] },
                )
            }
        // Only now: if the database did not answer, the next check looks at the same transfers again.
        alertedUntil = lateSince
    }

    private companion object {
        /** In one line. After a long outage there can be thousands. */
        const val MOST_NAMED = 10
    }
}
