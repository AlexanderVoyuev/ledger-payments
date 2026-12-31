package io.github.alexandervoyuev.ledgerpayments.transfers.domain.model

import java.time.Duration
import java.time.Instant

/** How long a request key is remembered, for sending as for reversing (Rule 5 of both specs). */
object RequestKey {
    private val REMEMBERED_FOR = Duration.ofHours(24)

    /** At [now], a request is remembered only if it was received after the returned moment. */
    fun rememberedAfter(now: Instant): Instant = now.minus(REMEMBERED_FOR)
}
