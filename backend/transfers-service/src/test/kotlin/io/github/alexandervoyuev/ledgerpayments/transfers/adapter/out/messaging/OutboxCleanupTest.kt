package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.messaging

import io.github.alexandervoyuev.ledgerpayments.transfers.TestcontainersConfiguration
import io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`out`.persistence.jooq.tables.references.OUTBOX_EVENT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.jooq.DSLContext
import org.jooq.JSONB
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jooq.test.autoconfigure.JooqTest
import org.springframework.context.annotation.Import
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@JooqTest
@Import(TestcontainersConfiguration::class)
internal class OutboxCleanupTest(
    @Autowired private val jooq: DSLContext,
) {
    private val cleanup = OutboxCleanup(jooq, Clock.fixed(Instant.parse("2027-01-08T10:15:30Z"), ZoneOffset.UTC))

    /**
     * Only an event published more than 7 days ago is removed (publish-transfer-events.md Rule 6). An unpublished one
     * is an outcome that nobody was told about, so the database itself refuses to delete it.
     */
    @Test
    fun removesOnlyEventsPublishedMoreThanSevenDaysAgo() {
        storeEvent(publishedAt = "2027-01-01T10:15:29.999999Z")
        val publishedSevenDaysAgo = storeEvent(publishedAt = "2027-01-01T10:15:30Z")
        val unpublished = storeEvent(publishedAt = null)

        cleanup.removeOldPublishedEvents()

        val kept = jooq.selectFrom(OUTBOX_EVENT).orderBy(OUTBOX_EVENT.SEQ).fetch(OUTBOX_EVENT.EVENT_KEY)
        kept shouldBe listOf(publishedSevenDaysAgo, unpublished)
        shouldThrow<Exception> {
            jooq.deleteFrom(OUTBOX_EVENT).where(OUTBOX_EVENT.EVENT_KEY.eq(unpublished)).execute()
        }.message shouldContain "is not published yet"
    }

    /** Stored long before the 7 days, which count from when it was published. Returns its transfer. */
    private fun storeEvent(publishedAt: String?): UUID =
        UUID.randomUUID().also {
            jooq
                .insertInto(OUTBOX_EVENT)
                .set(OUTBOX_EVENT.EVENT_KEY, it)
                .set(OUTBOX_EVENT.PAYLOAD, JSONB.valueOf("{}"))
                .set(OUTBOX_EVENT.STORED_AT, Instant.parse("2026-12-20T10:00:00Z"))
                .set(OUTBOX_EVENT.PUBLISHED_AT, publishedAt?.let(Instant::parse))
                .execute()
        }
}
