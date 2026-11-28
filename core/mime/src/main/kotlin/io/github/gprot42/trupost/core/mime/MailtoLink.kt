package io.github.gprot42.trupost.core.mime

import java.net.URLDecoder

/** A parsed `mailto:` link (RFC 6068): recipients and optional subject and body. */
data class MailtoLink(
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val body: String = "",
) {
    companion object {
        /** Lenient: unknown fields are ignored, and anything unparseable gives an empty link rather than an error. */
        fun parse(link: String): MailtoLink {
            val rest = link.trim().let { if (it.startsWith("mailto:", ignoreCase = true)) it.substring(7) else it }
            val path = rest.substringBefore('?')
            val query = if ('?' in rest) rest.substringAfter('?') else ""
            val fields = query.split('&').filter { '=' in it }.map { pair ->
                pair.substringBefore('=').lowercase() to decode(pair.substringAfter('='))
            }
            fun all(name: String) = fields.filter { it.first == name }.flatMap { addresses(it.second) }
            return MailtoLink(
                to = addresses(decode(path)) + all("to"),
                cc = all("cc"),
                bcc = all("bcc"),
                // Header values are single lines; a link must not be able to inject extra headers.
                subject = fields.firstOrNull { it.first == "subject" }?.second.orEmpty().lineSequence().joinToString(" ").trim(),
                body = fields.firstOrNull { it.first == "body" }?.second.orEmpty().replace("\r\n", "\n"),
            )
        }

        private fun addresses(s: String) = s.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && '\n' !in it && '\r' !in it }

        // RFC 6068 uses percent-encoding only: a literal '+' is a plus sign, not a space.
        private fun decode(s: String): String =
            runCatching { URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8) }.getOrDefault(s)
    }
}
