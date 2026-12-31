package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.RecoverySchedule
import org.jooq.Field
import org.jooq.impl.DSL.case_
import org.jooq.impl.DSL.coalesce
import java.time.Instant

/** [attempts] is empty until the recovery job has taken the row once. */
internal fun attemptsMade(attempts: Field<Int?>): Field<Int?> = coalesce(attempts, 0)

/** When a row that the recovery job takes at [now] is due again: the more [attempts] before this one, the later. */
internal fun dueAgain(
    attempts: Field<Int?>,
    now: Instant,
): Field<Instant?> {
    val afterFirstAttempts: Map<Int?, Instant?> =
        RecoverySchedule.FIRST_PAUSES.withIndex().associate { (made, pause) -> made to now + pause }
    return case_(attemptsMade(attempts))
        .mapValues(afterFirstAttempts)
        .otherwise(now + RecoverySchedule.LONGEST_PAUSE)
}
