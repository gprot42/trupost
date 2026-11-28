package io.github.gprot42.trupost.core.common

/** Masks personally identifiable data and secrets in free text. */
object Redactor {
    private val email = Regex("""([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")
    private val bearer = Regex("""(?i)(bearer\s+)[A-Za-z0-9\-._~+/]+=*""")
    private val keyValueSecret = Regex(
        """(?i)\b(access_token|refresh_token|id_token|password|passwd|client_secret|authorization)(["']?\s*[:=]\s*["']?)[^\s"',&]+""",
    )
    private val xoauth2 = Regex("""(?i)(AUTHENTICATE\s+XOAUTH2\s+)\S+""")

    fun redact(input: String): String = input
        .replace(bearer) { "${it.groupValues[1]}[REDACTED]" }
        .replace(xoauth2) { "${it.groupValues[1]}[REDACTED]" }
        .replace(keyValueSecret) { "${it.groupValues[1]}${it.groupValues[2]}[REDACTED]" }
        .replace(email) { "${it.groupValues[1]}***@${it.groupValues[2]}" }
}
