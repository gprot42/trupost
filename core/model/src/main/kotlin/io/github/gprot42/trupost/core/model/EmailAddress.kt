package io.github.gprot42.trupost.core.model

data class EmailAddress(val address: String, val name: String? = null) {
    /**
     * The name to show. A "name" that is itself a different email address ("service@paypal.com" sent
     * from elsewhere) is a classic phishing trick, so the real address is shown instead.
     */
    val displayName: String
        get() {
            val n = name?.trim()?.takeIf { it.isNotBlank() } ?: return address
            val shownAddress = Regex("""[^\s<>@]+@[^\s<>@]+\.[A-Za-z]{2,}""").find(n)?.value
            return if (shownAddress != null && !shownAddress.equals(address, ignoreCase = true)) address else n
        }

    /**
     * As written in an address line, in a form [parseList] reads back unchanged: a name with a comma in it
     * ("Doe, Jane") is quoted, or it would read as two people.
     */
    fun formatted(): String {
        val n = name?.replace(LineBreaks, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return address
        val safe = if (n.any { it in NeedsQuoting }) "\"" + n.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else n
        return "$safe <$address>"
    }

    companion object {
        private const val NeedsQuoting = ",;<>\"\\"
        private val LineBreaks = Regex("[\\r\\n]+")
        private val angle = Regex("""^(.*?)<\s*([^<>\s]+)\s*>\s*$""")

        /**
         * Parses an already-decoded address header such as
         * `"Doe, Jane" <jane@example.com>, bob@example.com`.
         * Lenient: never throws, skips empty entries.
         */
        fun parseList(header: String?): List<EmailAddress> =
            splitTopLevel(header.orEmpty()).mapNotNull(::parseOne)

        fun parseOne(raw: String): EmailAddress? {
            val text = raw.trim()
            if (text.isEmpty()) return null
            val m = angle.find(text)
            return if (m != null) {
                val name = unquote(m.groupValues[1].trim()).takeIf { it.isNotEmpty() }
                EmailAddress(m.groupValues[2], name)
            } else {
                EmailAddress(text)
            }
        }

        /** Splits on commas that are not inside quotes or angle brackets. */
        private fun splitTopLevel(s: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var inQuotes = false
            var inAngle = false
            var escaped = false
            for (c in s) {
                when {
                    escaped -> escaped = false
                    c == '\\' && inQuotes -> escaped = true
                    c == '"' -> inQuotes = !inQuotes
                    c == '<' && !inQuotes -> inAngle = true
                    c == '>' && !inQuotes -> inAngle = false
                    c == ',' && !inQuotes && !inAngle -> {
                        out += cur.toString()
                        cur.clear()
                        continue
                    }
                }
                cur.append(c)
            }
            out += cur.toString()
            return out
        }

        private fun unquote(s: String): String =
            if (s.length >= 2 && s.first() == '"' && s.last() == '"') {
                s.substring(1, s.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            } else {
                s
            }
    }
}
