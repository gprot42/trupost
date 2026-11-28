package io.github.gprot42.trupost.providers.gmail

/**
 * Collapses a page of Gmail history records into "messages to (re)fetch" and "messages to delete".
 * Records are applied in order, so a message added then deleted in the same window ends up deleted only.
 */
data class HistoryDelta(val changed: Set<String>, val removed: Set<String>) {
    companion object {
        fun from(history: List<History>): HistoryDelta {
            val changed = LinkedHashSet<String>()
            val removed = LinkedHashSet<String>()
            for (h in history.sortedBy { it.id.toBigIntegerOrNull() }) {
                val touched = h.messagesAdded.orEmpty() + h.labelsAdded.orEmpty() + h.labelsRemoved.orEmpty()
                touched.forEach { c ->
                    if (c.message.id !in removed) changed += c.message.id
                }
                h.messagesDeleted.orEmpty().forEach { c ->
                    changed -= c.message.id
                    removed += c.message.id
                }
            }
            return HistoryDelta(changed, removed)
        }
    }
}
