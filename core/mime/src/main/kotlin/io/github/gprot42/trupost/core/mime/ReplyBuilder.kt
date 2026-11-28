package io.github.gprot42.trupost.core.mime

import io.github.gprot42.trupost.core.model.EmailAddress

/** Pure rules for reply, reply-all and forward. No Android, no I/O. */
object ReplyBuilder {

    private val replyPrefix = Regex("""^\s*(re|aw|sv|antw)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val forwardPrefix = Regex("""^\s*(fwd?|wg|tr)\s*:\s*""", RegexOption.IGNORE_CASE)

    fun replySubject(subject: String): String =
        if (replyPrefix.containsMatchIn(subject)) subject.trim() else "Re: ${subject.trim()}".trimEnd()

    fun forwardSubject(subject: String): String =
        if (forwardPrefix.containsMatchIn(subject)) subject.trim() else "Fwd: ${subject.trim()}".trimEnd()

    data class Original(
        val from: EmailAddress,
        val replyTo: List<EmailAddress>,
        val to: List<EmailAddress>,
        val cc: List<EmailAddress>,
    )

    data class Recipients(val to: List<EmailAddress>, val cc: List<EmailAddress>)

    /**
     * Reply goes to Reply-To (or From). If I sent the original, reply goes to its recipients instead.
     * Reply-all adds the other To and Cc recipients, never including my own addresses, without duplicates.
     */
    fun recipients(original: Original, myAddresses: Set<String>, replyAll: Boolean): Recipients {
        fun EmailAddress.isMine() = address.lowercase() in myAddresses
        val iSentIt = original.from.isMine()
        val primary = when {
            iSentIt -> original.to
            original.replyTo.isNotEmpty() -> original.replyTo
            else -> listOf(original.from)
        }
        val to = primary.filterNot { it.isMine() && !iSentIt }.distinctByAddress()
        if (!replyAll) return Recipients(to.ifEmpty { primary.take(1) }, emptyList())

        val seen = to.map { it.address.lowercase() }.toMutableSet()
        val extraTo = original.to.filter { !it.isMine() && seen.add(it.address.lowercase()) }
        val cc = original.cc.filter { !it.isMine() && seen.add(it.address.lowercase()) }
        return Recipients(to + extraTo, cc)
    }

    fun references(originalReferences: String?, originalMessageId: String?): List<String> =
        (originalReferences.orEmpty().split(Regex("""\s+""")) + listOfNotNull(originalMessageId))
            .map { it.trim() }
            .filter { it.startsWith("<") && it.endsWith(">") }
            .distinct()
            .takeLast(20)

    fun quote(body: String, from: EmailAddress, date: String): String = buildString {
        append("\n\nOn ").append(date).append(", ").append(from.displayName).append(" wrote:\n")
        body.trimEnd().lines().forEach { append("> ").append(it).append('\n') }
    }

    fun forwardBlock(body: String, from: EmailAddress, date: String, subject: String, to: String): String = buildString {
        append("\n\n---------- Forwarded message ---------\n")
        append("From: ").append(from.name?.let { "$it <${from.address}>" } ?: from.address).append('\n')
        append("Date: ").append(date).append('\n')
        append("Subject: ").append(subject).append('\n')
        append("To: ").append(to).append("\n\n")
        append(body.trimEnd()).append('\n')
    }

    private fun List<EmailAddress>.distinctByAddress() = distinctBy { it.address.lowercase() }
}
