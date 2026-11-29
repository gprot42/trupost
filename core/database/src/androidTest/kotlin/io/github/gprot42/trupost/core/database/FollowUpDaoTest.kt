package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.FollowUpEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Telling whether a sent message got a reply, for follow-up reminders. */
class FollowUpDaoTest {
    private lateinit var db: MailDatabase
    private val mid = "<draft-1@x.test>"
    private val own = listOf("me@x.test")

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).allowMainThreadQueries().build()
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@x.test", null))
        // The sent copy, in Sent, in its conversation.
        store(msg("sent", "t1", from = "me@x.test", at = 1_000, header = mid), "SENT")
        db.followUpDao().insert(FollowUpEntity(mid, "a", "Quote", sentAtMillis = 1_000, dueAtMillis = 5_000))
    }

    @After
    fun tearDown() = db.close()

    private fun msg(id: String, thread: String, from: String, at: Long, header: String? = null, refs: String? = null) = MessageEntity(
        id, "a", thread, id, from, null, "", "Re: Quote", "", at, isRead = false, isStarred = false, hasAttachments = false,
        messageIdHeader = header, referencesHeader = refs,
    )

    private suspend fun store(m: MessageEntity, label: String) = db.messageDao().upsertWithLabels(listOf(m), listOf(MessageLabelEntity(m.id, label)))

    @Test
    fun noReplyYet() = runBlocking {
        assertFalse(db.followUpDao().hasReply("a", mid, 1_000, own))
        assertEquals("t1", db.followUpDao().threadOf("a", mid))
    }

    @Test
    fun aReplyInTheConversationCounts() = runBlocking {
        store(msg("r1", "t1", from = "ana@y.test", at = 2_000), "INBOX")
        assertTrue(db.followUpDao().hasReply("a", mid, 1_000, own))
    }

    @Test
    fun aReplyReferringToItCountsEvenInAnotherThread() = runBlocking {
        store(msg("r2", "t9", from = "ana@y.test", at = 2_000, refs = "<other@y.test> $mid"), "INBOX")
        assertTrue(db.followUpDao().hasReply("a", mid, 1_000, own))
    }

    @Test
    fun yourOwnLaterMessagesAndOlderOnesDont() = runBlocking {
        store(msg("mine", "t1", from = "ME@x.test", at = 3_000), "SENT")
        store(msg("old", "t1", from = "ana@y.test", at = 500), "INBOX")
        assertFalse(db.followUpDao().hasReply("a", mid, 1_000, own))
    }
}
