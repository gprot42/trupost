package io.github.gprot42.trupost.core.ai

/**
 * Splits a draft into what the user wrote and what follows it (signature, quoted reply, forwarded message), so AI
 * can rewrite or replace only the user's own words and leave the rest exactly as it was.
 */
object DraftText {
    private val BOUNDARY = Regex(
        """^(-- ?|>.*|On .+ wrote:|-{2,} ?Forwarded message ?-{2,}|-{2,} ?Original Message ?-{2,})$""",
        RegexOption.IGNORE_CASE,
    )

    /** Where the user's own writing ends. */
    private fun ownEnd(body: String): Int {
        var offset = 0
        for (line in body.split('\n')) {
            if (BOUNDARY.matches(line.trimEnd())) return offset
            offset += line.length + 1
        }
        return body.length
    }

    fun own(body: String): String = body.substring(0, ownEnd(body).coerceAtMost(body.length)).trim()

    /** [body] with the user's own part replaced by [text]; signature and quotes keep their place. */
    fun replaceOwn(body: String, text: String): String {
        val rest = body.substring(ownEnd(body).coerceAtMost(body.length)).trimStart('\n')
        return if (rest.isEmpty()) text.trim() else text.trim() + "\n\n" + rest
    }
}
