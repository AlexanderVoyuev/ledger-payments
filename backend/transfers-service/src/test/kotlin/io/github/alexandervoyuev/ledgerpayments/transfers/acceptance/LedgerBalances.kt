package io.github.alexandervoyuev.ledgerpayments.transfers.acceptance

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2
import com.github.tomakehurst.wiremock.http.ResponseDefinition
import com.github.tomakehurst.wiremock.stubbing.ServeEvent
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import tools.jackson.databind.json.JsonMapper

/**
 * The balances of the stand-in ledger. It books all postings of a request or none, one request at a time, and never
 * takes an account below zero (`book-journal-entry.md` Rule 3). A repeated request books nothing more (its Rule 5).
 * A reversal is the mirror of what was booked under the same key (`reverse-journal-entry.md` Rule 1).
 */
internal class LedgerBalances : ResponseDefinitionTransformerV2 {
    private val json = JsonMapper()
    private val minorOf = mutableMapOf<String, Long>()
    private val booked = mutableMapOf<String, Map<String, Long>>()
    private val reversed = mutableSetOf<String>()

    override fun getName() = NAME

    override fun applyGlobally() = false

    @Synchronized
    fun open(
        account: String,
        minor: Long,
    ) {
        minorOf[account] = minor
    }

    @Synchronized
    fun of(account: String): Long = minorOf.getValue(account)

    /** The `Idempotency-Key` of every booking, in order. */
    @Synchronized
    fun booked(): List<String> = booked.keys.toList()

    @Synchronized
    fun forget() {
        minorOf.clear()
        booked.clear()
        reversed.clear()
    }

    @Synchronized
    override fun transform(serveEvent: ServeEvent): ResponseDefinition {
        val key = serveEvent.request.getHeader("Idempotency-Key")
        val done = if (serveEvent.request.url == "/internal/reversals") reverse(key) else book(key, serveEvent)
        return if (done) serveEvent.responseDefinition else problem(422, "INSUFFICIENT_FUNDS").build()
    }

    /** False when an account does not cover its posting. Then nothing is booked. */
    private fun book(
        key: String,
        serveEvent: ServeEvent,
    ): Boolean {
        if (key in booked) return true
        val postings =
            json.readTree(serveEvent.request.body).required("postings").associate {
                it.required("accountId").asString() to it.required("amountMinor").longValue()
            }
        return move(postings).also { if (it) booked[key] = postings }
    }

    private fun reverse(key: String): Boolean {
        if (key in reversed) return true
        return move(booked.getValue(key).mapValues { -it.value }).also { if (it) reversed += key }
    }

    private fun move(postings: Map<String, Long>): Boolean {
        val after = postings.mapValues { (account, minor) -> of(account) + minor }
        if (after.values.any { it < 0 }) return false
        minorOf += after
        return true
    }

    companion object {
        const val NAME = "ledger-balances"
    }
}

/** A refusal by the ledger. */
internal fun problem(
    status: Int,
    code: String,
) = aResponse()
    .withStatus(status)
    .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
    .withBody(
        """
        {"title": "Refused", "status": $status, "detail": "Refused", "instance": "/internal", "code": "$code"}
        """,
    )
