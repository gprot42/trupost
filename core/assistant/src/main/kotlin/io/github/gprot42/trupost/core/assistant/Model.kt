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
    /** How the title reads, so it can be said again in the reader's language. [title] is the English. */
    val label: Label = Label.AS_IS,
    val labelArg: String? = null,
    /** Why it was found, for the same purpose; [reason] is the English. */
    val why: Why = Why.UNKNOWN,
    val whyArgs: List<String> = emptyList(),
    /** [detail] without the words and dates that need translating: names, carriers, flight numbers. */
    val plainDetail: String = detail,
)

/** The shape of a finding's title. */
enum class Label {
    /** The title needs no translating: a place, a route, an amount. */
    AS_IS,
    ARRIVING,

    /** Arriving at a time quoted from the email ([Finding.labelArg]). */
    ARRIVING_QUOTED,
    ON_THE_WAY,
    FLIGHT,
    DUE,
}

/** The shape of a finding's "Why is this here?". */
enum class Why {
    UNKNOWN,
    SCHEMA_DELIVERY,
    SCHEMA_DELIVERY_CARRIER,
    SCHEMA_ORDER,
    SCHEMA_FLIGHT,
    SCHEMA_HOTEL,
    SCHEMA_BILL,
    TRACKING_NUMBER,
    BOOKING_REFERENCE,
    BILL_AMOUNT,
    RECEIPT_AMOUNT,
}
