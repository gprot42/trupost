package io.github.gprot42.trupost.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemLabelsTest {
    @Test
    fun `out of Trash means back to where it was`() {
        fun place(vararg labels: String) = SystemLabels.placeOutOfTrash(labels.toSet())
        assertEquals("folder:Work", place("TRASH", "UNREAD", "folder:Work"))
        assertEquals(SystemLabels.ARCHIVE, place("TRASH", "ARCHIVE"))
        assertEquals(SystemLabels.SENT, place("TRASH", "SENT"))
        assertEquals("not known any more", SystemLabels.INBOX, place("TRASH", "STARRED"))
    }
}
