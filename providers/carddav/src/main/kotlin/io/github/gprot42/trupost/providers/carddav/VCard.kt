package io.github.gprot42.trupost.providers.carddav

/** What address suggestions need from one contact card. */
data class CardContact(val name: String?, val emails: List<String>)

/**
 * Reads the name and email addresses from vCards (versions 2.1, 3.0 and 4.0). Everything else on the card is
 * ignored: the app suggests addresses, it doesn't manage contacts.
 */
object VCard {
    fun parse(text: String): List<CardContact> {
        val cards = mutableListOf<CardContact>()
        var card: Card? = null
        for (line in unfold(text)) {
            val colon = line.indexOf(':').takeIf { it > 0 } ?: continue
            // "item1.EMAIL;TYPE=work" → "EMAIL"; parameters after ';', an Apple-style group before '.'.
            val property = line.substring(0, colon).substringBefore(';').substringAfterLast('.').uppercase()
            val value = line.substring(colon + 1)
            val isCard = value.equals("VCARD", ignoreCase = true)
            when {
                property == "BEGIN" && isCard -> card = Card()
                property == "END" && isCard -> {
                    card?.finished()?.let(cards::add)
                    card = null
                }
                else -> card?.take(property, value)
            }
        }
        return cards
    }

    /** The card being read. */
    private class Card {
        var name: String? = null
        var structured: String? = null
        val emails = mutableListOf<String>()

        fun take(property: String, value: String) {
            when (property) {
                "FN" -> name = unescape(value).trim().ifEmpty { null }
                "N" -> structured = nameFromParts(value)
                "EMAIL" -> unescape(value).trim().removePrefix("mailto:").takeIf(::looksLikeAddress)?.let { emails += it.lowercase() }
            }
        }

        /** A card without an address is of no use for suggestions. */
        fun finished(): CardContact? = if (emails.isEmpty()) null else CardContact(name ?: structured, emails.distinct())
    }

    /** A long line continues on the next one that starts with a space or tab. */
    private fun unfold(text: String): List<String> {
        val lines = mutableListOf<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && lines.isNotEmpty()) {
                lines[lines.lastIndex] = lines.last() + raw.substring(1)
            } else {
                lines += raw
            }
        }
        return lines
    }

    /** N is "Family;Given;Middle;Prefix;Suffix": used when a card has no FN, as old ones may not. */
    private fun nameFromParts(value: String): String? {
        val parts = value.split(';').map { unescape(it).trim() }
        return listOfNotNull(parts.getOrNull(3), parts.getOrNull(1), parts.getOrNull(2), parts.getOrNull(0), parts.getOrNull(4))
            .filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { null }
    }

    private fun unescape(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n', 'N' -> append(' ')
                    else -> append(next)
                }
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }

    private fun looksLikeAddress(s: String): Boolean = s.length in 3..MAX_ADDRESS && s.count { it == '@' } == 1 && s.none { it.isWhitespace() }

    private const val MAX_ADDRESS = 254
}
