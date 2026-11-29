package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.ServerFilterAction
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/** A sorting rule ready for the server: conditions, and the folder by its name on the server. */
data class SieveFilter(
    val fromContains: String,
    val subjectContains: String,
    val toContains: String,
    val action: ServerFilterAction,
    val folder: String? = null,
)

/** What the app keeps in its own script, read back so the out-of-office screen can show it. */
@Serializable
data class SieveSettings(
    val vacation: Vacation? = null,
    val filters: List<Filter> = emptyList(),
    /** Another script that was active before ours, which ours runs too (with the server's include). */
    val include: String? = null,
    /** Blocked senders: their mail goes to [blockedFolder] (Trash) before anything else runs. */
    val blocked: List<String> = emptyList(),
    val blockedFolder: String? = null,
) {
    @Serializable
    data class Vacation(val enabled: Boolean, val subject: String, val message: String, val endsAtMillis: Long? = null)

    @Serializable
    data class Filter(val from: String, val subject: String, val to: String, val action: ServerFilterAction, val folder: String? = null)

    val isEmpty: Boolean get() = vacation?.enabled != true && filters.isEmpty() && blocked.isEmpty()

    fun autoReply(): AutoReply? = vacation?.let { AutoReply(it.enabled, it.subject, it.message, it.endsAtMillis) }
}

/**
 * Builds the Sieve script (RFC 5228) the app keeps on an IMAP server: an out-of-office reply (vacation, RFC 5230)
 * and your sorting rules (fileinto, and imap4flags for read and starred). The settings also go in a comment at the
 * top, so they can be read back exactly; the script is made again from them on every change.
 */
object SieveScript {
    /** The script's name on the server. */
    const val NAME = "trupost"

    private const val META = "# trupost-settings: "
    private const val VACATION_DAYS = 1
    private val json = Json { ignoreUnknownKeys = true }
    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC)

    /** The settings kept in a script this app made, or null for any other script. */
    fun read(script: String?): SieveSettings? {
        val line = script?.lineSequence()?.firstOrNull { it.startsWith(META) } ?: return null
        return runCatching {
            json.decodeFromString(SieveSettings.serializer(), String(Base64.getDecoder().decode(line.removePrefix(META).trim()), Charsets.UTF_8))
        }.getOrNull()
    }

    /**
     * The script for [settings]. [extensions] are what the server runs; a rule or reply that needs one it lacks is
     * refused with [IllegalArgumentException] rather than left out without a word. [addresses] are yours, so the
     * server knows which mail is to you.
     */
    fun build(settings: SieveSettings, extensions: Set<String>, addresses: List<String>): String {
        val needs = linkedSetOf<String>()
        val body = StringBuilder()
        // First, so a blocked sender gets no out-of-office reply and isn't sorted anywhere else.
        if (settings.blocked.isNotEmpty()) {
            needs += "fileinto"
            val folder = quote(requireNotNull(settings.blockedFolder) { "no Trash folder for blocked senders" })
            body.append("if address :is \"from\" ").append(list(settings.blocked)).append(" {\r\n    fileinto ").append(folder)
                .append(";\r\n    stop;\r\n}\r\n\r\n")
        }
        settings.vacation?.takeIf { it.enabled }?.let { body.append(vacation(it, addresses, needs)) }
        if (settings.filters.isNotEmpty()) {
            body.append(settings.filters.mapIndexed { i, filter -> filter(filter, first = i == 0, needs) }.joinToString("\r\n")).append("\r\n\r\n")
        }
        settings.include?.let {
            needs += "include"
            body.append("include :personal ").append(quote(it)).append(";\r\n")
        }
        val missing = needs - extensions
        require(missing.isEmpty()) { "the server can't run: ${missing.joinToString()}" }

        val meta = Base64.getEncoder().encodeToString(json.encodeToString(SieveSettings.serializer(), settings).toByteArray(Charsets.UTF_8))
        return buildString {
            append("# Made by Trupost. Change these settings in the app: edits made here are replaced.\r\n")
            append(META).append(meta).append("\r\n")
            if (needs.isNotEmpty()) append("require [").append(needs.joinToString(", ") { quote(it) }).append("];\r\n")
            append("\r\n").append(body)
        }
    }

    private fun vacation(v: SieveSettings.Vacation, addresses: List<String>, needs: MutableSet<String>): String {
        needs += "vacation"
        val reply = buildString {
            append("vacation :days ").append(VACATION_DAYS)
            if (v.subject.isNotBlank()) append(" :subject ").append(quote(v.subject))
            if (addresses.isNotEmpty()) append(" :addresses ").append(list(addresses))
            append(' ').append(quote(v.message)).append(';')
        }
        val ends = v.endsAtMillis ?: return "$reply\r\n\r\n"
        // Until the end time (UTC): any earlier day, or the same day before that time. Dates and times compare as text.
        needs += listOf("date", "relational")
        val at = Instant.ofEpochMilli(ends)
        val day = quote(DATE.format(at))
        val time = quote(TIME.format(at))
        return "if anyof (currentdate :zone \"+0000\" :value \"lt\" \"date\" $day,\r\n" +
            "          allof (currentdate :zone \"+0000\" :is \"date\" $day, currentdate :zone \"+0000\" :value \"lt\" \"time\" $time)) {\r\n" +
            "    $reply\r\n}\r\n\r\n"
    }

    private fun filter(f: SieveSettings.Filter, first: Boolean, needs: MutableSet<String>): String {
        val tests = listOfNotNull(
            f.from.trim().takeIf { it.isNotEmpty() }?.let { "header :contains \"from\" ${quote(it)}" },
            f.subject.trim().takeIf { it.isNotEmpty() }?.let { "header :contains \"subject\" ${quote(it)}" },
            f.to.trim().takeIf { it.isNotEmpty() }?.let { "header :contains [\"to\", \"cc\"] ${quote(it)}" },
        )
        require(tests.isNotEmpty()) { "a rule needs a condition" }
        val action = when (f.action) {
            ServerFilterAction.MOVE, ServerFilterAction.ARCHIVE, ServerFilterAction.TRASH -> {
                needs += "fileinto"
                "fileinto ${quote(requireNotNull(f.folder) { "no folder for the rule" })};"
            }
            ServerFilterAction.READ -> {
                needs += "imap4flags"
                "addflag \"\\\\Seen\";"
            }
            ServerFilterAction.STAR -> {
                needs += "imap4flags"
                "addflag \"\\\\Flagged\";"
            }
        }
        // if / elsif: the first rule that matches decides, as on the phone, without "stop" ending the script.
        val test = tests.singleOrNull() ?: "allof (${tests.joinToString(", ")})"
        return (if (first) "if " else "elsif ") + test + " {\r\n    $action\r\n}"
    }

    private fun list(items: List<String>) = "[" + items.joinToString(", ") { quote(it) } + "]"

    /** A Sieve quoted string: only backslash and double quote need escaping; line breaks may stay. */
    internal fun quote(s: String) =
        "\"" + s.replace("\r\n", "\n").replace("\n", "\r\n").replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
