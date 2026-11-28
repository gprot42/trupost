package io.github.gprot42.trupost.core.data

import java.net.URI
import java.net.URLDecoder

/**
 * How a sender lets you unsubscribe, from RFC 2369 (List-Unsubscribe) and RFC 8058 (one-click).
 * Preference order: one-click HTTPS POST (no page, no tracking), then an email, then a web page.
 */
data class UnsubscribeOptions(
    val oneClickUrl: String?,
    val mailto: Mailto?,
    val webUrl: String?,
) {
    data class Mailto(val address: String, val subject: String, val body: String)

    val best: Method?
        get() = when {
            oneClickUrl != null -> Method.ONE_CLICK
            mailto != null -> Method.EMAIL
            webUrl != null -> Method.WEB
            else -> null
        }

    enum class Method { ONE_CLICK, EMAIL, WEB }

    companion object {
        private val bracketed = Regex("""<\s*([^>]+?)\s*>""")

        fun parse(listUnsubscribe: String?, listUnsubscribePost: String?): UnsubscribeOptions? {
            if (listUnsubscribe.isNullOrBlank()) return null
            val uris = bracketed.findAll(listUnsubscribe).map { it.groupValues[1] }.toList()
            val https = uris.firstOrNull { it.startsWith("https://", ignoreCase = true) }
            val http = https ?: uris.firstOrNull { it.startsWith("http://", ignoreCase = true) }
            val oneClick = listUnsubscribePost?.replace(" ", "")?.equals("List-Unsubscribe=One-Click", ignoreCase = true) == true
            val mailto = uris.firstOrNull { it.startsWith("mailto:", ignoreCase = true) }?.let(::parseMailto)
            val options = UnsubscribeOptions(
                // One-click is only honoured over HTTPS: a plain-HTTP POST could be tampered with or spied on.
                oneClickUrl = if (oneClick) https else null,
                mailto = mailto,
                webUrl = http,
            )
            return options.takeIf { it.best != null }
        }

        private fun parseMailto(uri: String): Mailto? = runCatching {
            val rest = uri.substringAfter(':')
            val address = URLDecoder.decode(rest.substringBefore('?'), "UTF-8").trim()
            if (!address.contains('@')) return null
            val params = rest.substringAfter('?', "").split('&').filter { it.contains('=') }.associate {
                it.substringBefore('=').lowercase() to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            Mailto(address, params["subject"] ?: "unsubscribe", params["body"] ?: "unsubscribe")
        }.getOrNull()

        /** Host shown to the user before opening an unsubscribe page in the browser. */
        fun host(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty()
    }
}
