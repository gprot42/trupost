package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageDaoTest {
    private lateinit var db: MailDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun msg(id: String, thread: String, at: Long, read: Boolean = true) = MessageEntity(
        id = id, accountId = "a", threadId = thread, remoteId = id, fromAddress = "$id@x.com", fromName = null,
        toLine = "", subject = "s-$id", snippet = "", receivedAtMillis = at, isRead = read,
        isStarred = false, hasAttachments = false,
    )

    private suspend fun seed() {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.GMAIL, "me@x.com", null))
        val dao = db.messageDao()
        // Thread t1: inbox message + newer sent reply. Thread t2: archived only. Thread t3: inbox, unread.
        dao.upsertWithLabels(
            listOf(msg("m1", "t1", 100, read = false), msg("m2", "t1", 300), msg("m3", "t2", 400), msg("m4", "t3", 200, read = false)),
            listOf(
                MessageLabelEntity("m1", "INBOX"),
                MessageLabelEntity("m2", "SENT"),
                MessageLabelEntity("m4", "INBOX"),
            ),
        )
    }

    @Test
    fun inboxGroupsByThreadAndShowsNewestMessage() = runTest {
        seed()
        val rows = db.messageDao().observeThreadsWithLabel("INBOX").first()
        assertEquals(listOf("t1", "t3"), rows.map { it.message.threadId })
        assertEquals("m2", rows[0].message.id) // newest in thread, even though it's not in INBOX
        assertEquals(2, rows[0].messageCount)
        assertEquals(1, rows[0].unreadCount)
    }

    @Test
    fun relabelReplacesOldLabels() = runTest {
        seed()
        val dao = db.messageDao()
        dao.upsertWithLabels(listOf(msg("m4", "t3", 200)), listOf(MessageLabelEntity("m4", "ARCHIVE")))
        assertEquals(listOf("t1"), dao.observeThreadsWithLabel("INBOX").first().map { it.message.threadId })
    }

    @Test
    fun upsertKeepsCachedBodyAndDeleteCascades() = runTest {
        seed()
        val dao = db.messageDao()
        dao.saveBody(
            MessageBodyEntity("m1", "<p>hi</p>", null, 1),
            listOf(AttachmentEntity("m1|2", "m1", "att", "a.pdf", "application/pdf", 10, false, null)),
        )
        dao.upsertWithLabels(listOf(msg("m1", "t1", 100, read = true)), listOf(MessageLabelEntity("m1", "INBOX")))
        assertTrue(dao.hasBody("m1"))

        dao.delete(listOf("m1"))
        assertTrue(!dao.hasBody("m1"))
        assertNull(dao.attachment("m1|2"))
    }

    @Test
    fun missingBodiesOnlyReturnsLabelledMessagesWithoutBody() = runTest {
        seed()
        val dao = db.messageDao()
        dao.upsertBody(MessageBodyEntity("m4", null, "x", 1))
        assertEquals(listOf("m1"), dao.missingBodies("a", "INBOX", 10).map { it.id })
    }
}
