package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.data.MovePlan.Group
import org.junit.Assert.assertEquals
import org.junit.Test

class MovePlanTest {
    @Test
    fun `report spam from the inbox, leaving your sent reply alone`() {
        val plan = MovePlan.plan(listOf("in" to setOf("INBOX", "UNREAD"), "mine" to setOf("SENT")), "SPAM")
        assertEquals(listOf(Group(listOf("in"), setOf("SPAM"), setOf("INBOX"))), plan)
    }

    @Test
    fun `IMAP folder to folder replaces the location, keeps read and starred`() {
        val plan = MovePlan.plan(listOf("a" to setOf("folder:Work", "STARRED")), "folder:Receipts")
        assertEquals(listOf(Group(listOf("a"), setOf("folder:Receipts"), setOf("folder:Work"))), plan)
    }

    @Test
    fun `a Gmail label move leaves the inbox but keeps other labels`() {
        val plan = MovePlan.plan(listOf("g" to setOf("INBOX", "Label_7", "IMPORTANT")), "Label_9")
        assertEquals(listOf(Group(listOf("g"), setOf("Label_9"), setOf("INBOX"))), plan)
    }

    @Test
    fun `back to the inbox from archive or spam, trash untouched, nothing to do is skipped`() {
        val plan = MovePlan.plan(
            listOf("arch" to setOf("ARCHIVE"), "spam" to setOf("SPAM"), "gone" to setOf("TRASH", "INBOX"), "here" to setOf("INBOX")),
            "INBOX",
        )
        assertEquals(
            setOf(Group(listOf("arch"), setOf("INBOX"), setOf("ARCHIVE")), Group(listOf("spam"), setOf("INBOX"), setOf("SPAM"))),
            plan.toSet(),
        )
    }

    @Test
    fun `messages needing the same change are grouped`() {
        val plan = MovePlan.plan(listOf("1" to setOf("INBOX"), "2" to setOf("INBOX", "UNREAD")), "ARCHIVE")
        assertEquals(listOf(Group(listOf("1", "2"), setOf("ARCHIVE"), setOf("INBOX"))), plan)
    }
}
