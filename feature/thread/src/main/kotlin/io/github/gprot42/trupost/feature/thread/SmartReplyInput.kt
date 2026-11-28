package io.github.gprot42.trupost.feature.thread

import io.github.gprot42.trupost.core.data.ChatTurn
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.ThreadSummary

object SmartReplyInput {
    private const val MAX_TURNS = 5
    private const val MAX_CHARS = 400

    /**
     * The conversation to suggest replies for, or null when suggestions don't fit: the newest message is
     * yours, from a newsletter or automated sender, or has no readable text yet.
     */
    fun turns(messages: List<MessageDetail>, ownAddresses: Set<String>): List<ChatTurn>? {
        val latest = messages.lastOrNull() ?: return null
        val from = latest.summary.from.address.lowercase()
        if (from in ownAddresses) return null
        if (latest.summary.listUnsubscribe != null || ThreadSummary.isAutomated(from)) return null
        val turns = messages.takeLast(MAX_TURNS).mapNotNull { m ->
            val text = newText(m)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ChatTurn(text, m.summary.from.address.lowercase() in ownAddresses, m.summary.receivedAt.toEpochMilli(), m.summary.from.address.lowercase())
        }
        return turns.takeIf { it.lastOrNull()?.fromMe == false }
    }

    /** The part of a message its author wrote: no quoted history, no signature, kept short. */
    internal fun newText(m: MessageDetail): String? {
        val body = m.body ?: return null
        val full = body.plainText?.takeIf { it.isNotBlank() } ?: body.html?.let(HtmlSanitizer::toPlainText) ?: return null
        val kept = mutableListOf<String>()
        for (line in full.lines()) {
            val t = line.trim()
            if (t == "--" || t == "-- " || t.startsWith(">")) break
            if (QUOTE_HEADER.containsMatchIn(t)) break
            kept += t
        }
        return kept.joinToString(" ").replace(Regex("\\s+"), " ").trim().take(MAX_CHARS)
    }

    private val QUOTE_HEADER = Regex("""^(On .+ wrote:|-+ ?Original Message ?-+|From: .+)$""", RegexOption.IGNORE_CASE)
}
