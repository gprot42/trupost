package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.model.ThreadId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The conversations the inbox is showing, newest first, so an open conversation knows its neighbours
 * ("after archiving, open the next one"). Only the inbox publishes; a conversation opened from anywhere else
 * isn't in the list and goes back instead.
 */
@Singleton
class OpenedFromList @Inject constructor() {
    @Volatile
    var threads: List<ThreadId> = emptyList()

    /** The conversation to show after [current] leaves the list, or null to go back. */
    fun neighbour(current: ThreadId, action: AfterThreadAction): ThreadId? = neighbour(threads, current, action)

    companion object {
        fun neighbour(list: List<ThreadId>, current: ThreadId, action: AfterThreadAction): ThreadId? {
            val i = list.indexOf(current)
            if (i < 0) return null
            return when (action) {
                AfterThreadAction.LIST -> null
                AfterThreadAction.NEWER -> list.getOrNull(i - 1)
                AfterThreadAction.OLDER -> list.getOrNull(i + 1)
            }
        }
    }
}
