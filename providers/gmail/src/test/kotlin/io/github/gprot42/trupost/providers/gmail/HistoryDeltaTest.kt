package io.github.gprot42.trupost.providers.gmail

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryDeltaTest {
    private fun ch(id: String) = HistoryMessageChange(MessageRef(id))

    @Test
    fun `adds and label changes become refetches`() {
        val d = HistoryDelta.from(
            listOf(
                History("1", messagesAdded = listOf(ch("a"))),
                History("2", labelsRemoved = listOf(ch("b"))),
                History("3", labelsAdded = listOf(ch("a"))),
            ),
        )
        assertEquals(setOf("a", "b"), d.changed)
        assertEquals(emptySet<String>(), d.removed)
    }

    @Test
    fun `delete wins over earlier add`() {
        val d = HistoryDelta.from(
            listOf(
                History("1", messagesAdded = listOf(ch("a"))),
                History("2", messagesDeleted = listOf(ch("a"))),
            ),
        )
        assertEquals(emptySet<String>(), d.changed)
        assertEquals(setOf("a"), d.removed)
    }

    @Test
    fun `records are applied in history order even if out of order`() {
        val d = HistoryDelta.from(
            listOf(
                History("20", messagesDeleted = listOf(ch("a"))),
                History("10", labelsAdded = listOf(ch("a"))),
            ),
        )
        assertEquals(setOf("a"), d.removed)
        assertEquals(emptySet<String>(), d.changed)
    }
}
