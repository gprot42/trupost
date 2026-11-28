package io.github.gprot42.trupost.core.assistant

import java.time.Instant

enum class Kind { PACKAGE, FLIGHT, HOTEL, BILL, RECEIPT }

/** Where a finding came from; shown to the user in "Why is this here?". */
enum class Source { SCHEMA_ORG, PATTERN }

/** What the extractors see: one message, already decoded. */
data class AssistantInput(
    val subject: String,
    val fromAddress: String,
    val fromName: String?,
    val receivedAt: Instant,
    val html: String?,
    val plainText: String?,
)

/**
 * One thing worth surfacing. [reason] is plain language for the user ("Found a UPS tracking number…").
 * [eventAt] is the moment that matters: delivery, departure, check-in, or payment due.
 */
data class Finding(
    val kind: Kind,
    val title: String,
    val detail: String,
    val eventAt: Instant?,
    val reference: String?,
    val amount: String?,
    val url: String?,
    val source: Source,
    val reason: String,
)
