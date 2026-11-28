package io.github.gprot42.trupost.core.mime

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** An answer to an invitation, as iCalendar calls it. */
enum class InviteAnswer(val partstat: String) { ACCEPT("ACCEPTED"), MAYBE("TENTATIVE"), DECLINE("DECLINED") }

/**
 * A meeting invitation (or its cancellation) from an iCalendar attachment: enough to show it and to answer it.
 * Lenient: anything unreadable gives null rather than an error, since this text comes from other people.
 */
data class CalendarInvite(
    /** REQUEST (an invitation), CANCEL, REPLY… */
    val method: String,
    val uid: String,
    val sequence: Int,
    val summary: String,
    val location: String,
    val start: Instant?,
    val end: Instant?,
    /** An all-day event: [start] and [end] are midnights and only the dates mean anything. */
    val allDay: Boolean,
    val organizerEmail: String?,
    val organizerName: String?,
    val attendees: List<String>,
    /** The original date lines, repeated in a reply so the organiser's calendar matches it to the right event. */
    private val echoed: List<String>,
) {
    val isRequest: Boolean get() = method.equals("REQUEST", ignoreCase = true)
    val isCancelled: Boolean get() = method.equals("CANCEL", ignoreCase = true)

    /**
     * The iTIP reply (RFC 5546) that tells the organiser's calendar the answer: the same event, with only this
     * attendee and their status.
     */
    fun reply(answer: InviteAnswer, attendeeEmail: String, attendeeName: String?, now: Instant = Instant.now()): String {
        val name = attendeeName?.takeIf { it.isNotBlank() }?.let { ";CN=${quoteParam(it)}" }.orEmpty()
        val lines = buildList {
            add("BEGIN:VCALENDAR")
            add("PRODID:-//Mail//Android//EN")
            add("VERSION:2.0")
            add("METHOD:REPLY")
            add("BEGIN:VEVENT")
            add("UID:$uid")
            add("SEQUENCE:$sequence")
            add("DTSTAMP:${STAMP.format(now)}")
            addAll(echoed)
            organizerEmail?.let { add("ORGANIZER:mailto:$it") }
            add("ATTENDEE;PARTSTAT=${answer.partstat}$name:mailto:$attendeeEmail")
            if (summary.isNotEmpty()) add("SUMMARY:${escapeText(summary)}")
            add("END:VEVENT")
            add("END:VCALENDAR")
        }
        return lines.joinToString("\r\n", postfix = "\r\n") { fold(it) }
    }

    /**
     * The iTIP counter-proposal (RFC 5546): the same event starting at [newStart] and lasting as long as before,
     * for the organiser to take or leave. Calendars that understand it offer to move the event; the rest show
     * the email it travels in, which says the same in words.
     */
    fun counter(newStart: Instant, attendeeEmail: String, attendeeName: String?, now: Instant = Instant.now()): String {
        val name = attendeeName?.takeIf { it.isNotBlank() }?.let { ";CN=${quoteParam(it)}" }.orEmpty()
        val length = if (start != null && end != null) java.time.Duration.between(start, end) else null
        val lines = buildList {
            add("BEGIN:VCALENDAR")
            add("PRODID:-//Mail//Android//EN")
            add("VERSION:2.0")
            add("METHOD:COUNTER")
            add("BEGIN:VEVENT")
            add("UID:$uid")
            add("SEQUENCE:$sequence")
            add("DTSTAMP:${STAMP.format(now)}")
            // Which occurrence of a repeating event this is about stays as it was; the times are the new ones.
            addAll(echoed.filter { it.startsWith("RECURRENCE-ID", ignoreCase = true) })
            add("DTSTART:${STAMP.format(newStart)}")
            length?.let { add("DTEND:${STAMP.format(newStart.plus(it))}") }
            organizerEmail?.let { add("ORGANIZER:mailto:$it") }
            add("ATTENDEE;PARTSTAT=TENTATIVE$name:mailto:$attendeeEmail")
            if (summary.isNotEmpty()) add("SUMMARY:${escapeText(summary)}")
            add("END:VEVENT")
            add("END:VCALENDAR")
        }
        return lines.joinToString("\r\n", postfix = "\r\n") { fold(it) }
    }

    companion object {
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        private val LOCAL = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
        private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd")
        private const val MAX_LINE = 73
        private const val MAX_INPUT = 200_000

        /** The first event in [ics], or null if there is none or it can't be read. */
        fun parse(ics: String, zone: ZoneId = ZoneId.systemDefault()): CalendarInvite? = runCatching {
            val lines = unfold(ics.take(MAX_INPUT))
            val method = lines.firstOrNull { it.name == "METHOD" }?.value.orEmpty().ifEmpty { "PUBLISH" }
            val from = lines.indexOfFirst { it.name == "BEGIN" && it.value.equals("VEVENT", true) }
            val to = lines.indexOfFirst { it.name == "END" && it.value.equals("VEVENT", true) }
            if (from < 0 || to < from) return null
            // Alarms and other nested blocks have their own properties; only the event's own count.
            val event = withoutNested(lines.subList(from + 1, to))
            fun first(name: String) = event.firstOrNull { it.name == name }
            val uid = first("UID")?.value?.takeIf { it.isNotBlank() } ?: return null
            val start = first("DTSTART")
            val end = first("DTEND")
            val organizer = first("ORGANIZER")
            CalendarInvite(
                method = method.uppercase(),
                uid = uid,
                sequence = first("SEQUENCE")?.value?.trim()?.toIntOrNull() ?: 0,
                summary = unescapeText(first("SUMMARY")?.value.orEmpty()),
                location = unescapeText(first("LOCATION")?.value.orEmpty()),
                start = start?.let { time(it, zone) },
                end = end?.let { time(it, zone) },
                allDay = start?.params?.get("VALUE").equals("DATE", true) || start?.value?.trim()?.length == DATE_LENGTH,
                organizerEmail = organizer?.value?.let(::mailto),
                organizerName = organizer?.params?.get("CN")?.trim('"')?.takeIf { it.isNotBlank() },
                attendees = event.filter { it.name == "ATTENDEE" }.mapNotNull { mailto(it.value) },
                echoed = event.filter { it.name in setOf("DTSTART", "DTEND", "RECURRENCE-ID") }.map { it.raw },
            )
        }.getOrNull()

        private data class Line(val name: String, val params: Map<String, String>, val value: String, val raw: String)

        private const val DATE_LENGTH = 8

        /** Joins folded lines (a continuation starts with a space or tab) and splits each into name, parameters and value. */
        private fun unfold(ics: String): List<Line> {
            val joined = mutableListOf<String>()
            for (raw in ics.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
                if ((raw.startsWith(" ") || raw.startsWith("\t")) && joined.isNotEmpty()) {
                    joined[joined.lastIndex] = joined.last() + raw.substring(1)
                } else if (raw.isNotBlank()) {
                    joined += raw
                }
            }
            return joined.mapNotNull { line ->
                val colon = valueStart(line)
                if (colon < 0) return@mapNotNull null
                val head = line.substring(0, colon).split(';')
                val params = head.drop(1).mapNotNull { p ->
                    p.substringBefore('=', "").takeIf { it.isNotEmpty() }?.let { it.uppercase() to p.substringAfter('=') }
                }.toMap()
                Line(head.first().uppercase(), params, line.substring(colon + 1), line)
            }
        }

        /** The colon that ends the name and parameters: the first one outside a quoted parameter value. */
        private fun valueStart(line: String): Int {
            var quoted = false
            line.forEachIndexed { i, c ->
                if (c == '"') quoted = !quoted
                if (c == ':' && !quoted) return i
            }
            return -1
        }

        private fun withoutNested(lines: List<Line>): List<Line> {
            var depth = 0
            return lines.filter { line ->
                when (line.name) {
                    "BEGIN" -> { depth++; false }
                    "END" -> { depth--; false }
                    else -> depth == 0
                }
            }
        }

        /** UTC ("…Z"), a named zone (TZID), a plain date (all day), or local time in the reader's zone. */
        private fun time(line: Line, zone: ZoneId): Instant? = runCatching {
            val v = line.value.trim()
            when {
                v.length == DATE_LENGTH -> LocalDate.parse(v, DATE).atStartOfDay(zone).toInstant()
                v.endsWith("Z") -> LocalDateTime.parse(v.dropLast(1), LOCAL).toInstant(ZoneOffset.UTC)
                else -> {
                    val named = line.params["TZID"]?.trim('"')?.let { runCatching { ZoneId.of(it) }.getOrNull() }
                    LocalDateTime.parse(v, LOCAL).atZone(named ?: zone).toInstant()
                }
            }
        }.getOrNull()

        private fun mailto(value: String): String? =
            value.trim().removePrefix("mailto:").removePrefix("MAILTO:").takeIf { '@' in it && ' ' !in it }

        private fun unescapeText(s: String) = s.replace("\\n", "\n").replace("\\N", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")

        private fun escapeText(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")

        /** A parameter value can't contain quotes, and needs quoting if it has a colon, semicolon or comma. */
        private fun quoteParam(s: String): String {
            val clean = s.replace("\"", "").replace("\r", " ").replace("\n", " ")
            return if (clean.any { it in ":;," }) "\"$clean\"" else clean
        }

        /** Lines longer than 75 bytes are folded onto continuation lines. */
        private fun fold(line: String): String = line.chunked(MAX_LINE).joinToString("\r\n ")
    }
}
