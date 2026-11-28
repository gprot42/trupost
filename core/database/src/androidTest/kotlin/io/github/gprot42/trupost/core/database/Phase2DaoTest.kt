package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase2DaoTest {
    private lateinit var db: MailDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seed() {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.GMAIL, "me@x.com", null))
        db.messageDao().upsertWithLabels(
            listOf(
                MessageEntity("m1", "a", "t1", "r1", "x@x.com", null, "", "s", "", 100, isRead = false, isStarred = false, hasAttachments = false),
                MessageEntity("m2", "a", "t2", "r2", "y@x.com", null, "", "s", "", 200, isRead = true, isStarred = false, hasAttachments = false),
            ),
            listOf(MessageLabelEntity("m1", "INBOX"), MessageLabelEntity("m1", "UNREAD"), MessageLabelEntity("m2", "INBOX")),
        )
    }

    @Test
    fun labelChangeUpdatesFlagsAndInbox() = runTest {
        seed()
        val dao = db.messageDao()
        dao.applyLabelChange(listOf("m1"), add = setOf("STARRED"), remove = setOf("UNREAD", "INBOX"))
        val m1 = dao.get("m1")!!
        assertTrue(m1.isRead)
        assertTrue(m1.isStarred)
        assertEquals(listOf("t2"), dao.observeThreadsWithLabel("INBOX").first().map { it.message.threadId })
    }

    @Test
    fun trashedThreadsLeaveInboxEvenWithInboxLabel() = runTest {
        seed()
        db.messageDao().applyLabelChange(listOf("m2"), add = setOf("TRASH"), remove = emptySet())
        assertEquals(listOf("t1"), db.messageDao().observeThreadsWithLabel("INBOX").first().map { it.message.threadId })
    }

    @Test
    fun pendingOpsTrackTheirMessagesAndCascade() = runTest {
        seed()
        val ops = db.pendingOpDao()
        val id = ops.enqueue(PendingOpEntity(accountId = "a", kind = "MODIFY", removeLabels = "INBOX", createdAtMillis = 1), listOf("m1", "m2"))
        assertEquals(setOf("m1", "m2"), ops.pendingMessageIds("a").toSet())
        ops.delete(id)
        assertTrue(ops.pendingMessageIds("a").isEmpty())
    }

    @Test
    fun outboxTransitionsAreAtomic() = runTest {
        seed()
        val drafts = db.draftDao()
        drafts.upsert(DraftEntity(id = "d", accountId = "a", toLine = "x@x.com", updatedAtMillis = 1))

        assertEquals(1, drafts.markQueued("d", sendAt = 10, now = 1))
        assertEquals(0, drafts.markQueued("d", sendAt = 10, now = 1)) // already queued

        // Undo wins: sending must then do nothing.
        assertEquals(1, drafts.cancelQueued("d"))
        assertEquals(0, drafts.markSending("d"))

        // Send wins: undo must then fail.
        drafts.markQueued("d", sendAt = 10, now = 2)
        assertEquals(1, drafts.markSending("d"))
        assertEquals(0, drafts.cancelQueued("d"))
        assertEquals("SENDING", drafts.get("d")!!.draft.status)
    }

    @Test
    fun deletingAccountRemovesItsDrafts() = runTest {
        seed()
        db.draftDao().upsert(DraftEntity(id = "d", accountId = "a", updatedAtMillis = 1))
        db.accountDao().delete("a")
        assertFalse(db.draftDao().get("d") != null)
    }
}
