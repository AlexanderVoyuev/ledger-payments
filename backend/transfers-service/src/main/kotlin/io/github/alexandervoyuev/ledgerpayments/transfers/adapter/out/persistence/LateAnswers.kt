package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.TableField
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.noCondition
import java.time.Instant
import java.util.UUID

/**
 * Finds what the ledger has not answered for in an hour, each only once, so one that stays stuck does not hide the
 * next. After a restart, all of them are found again.
 *
 * @property named what the alert names
 * @property waitingSince when it was asked for
 */
internal class LateAnswers(
    private val jooq: DSLContext,
    private val named: TableField<*, UUID?>,
    private val waitingSince: TableField<*, Instant?>,
    private val unfinished: Condition,
) {
    /** Those that were waiting since then or longer have been found. */
    @Volatile
    private var foundUntil: Instant? = null

    /** Null when there are no new ones. */
    fun findNew(now: Instant): Late? {
        val lateSince = now - RecoverySchedule.ALERT_AFTER
        val total = count().over()
        val late =
            jooq
                .select(named, total)
                .from(named.table)
                .where(unfinished)
                .and(waitingSince.le(lateSince))
                .and(foundUntil?.let(waitingSince::gt) ?: noCondition())
                .orderBy(waitingSince)
                .limit(MOST_NAMED)
                .fetch()
        // Only now: if the database did not answer, the next check looks at the same ones again.
        foundUntil = lateSince
        return if (late.isEmpty()) null else Late(late.first()[total], late.map { it[named] })
    }

    data class Late(
        val total: Int,
        val oldestFirst: List<UUID?>,
    )

    private companion object {
        /** In one line. After a long outage there can be thousands. */
        const val MOST_NAMED = 10
    }
}
