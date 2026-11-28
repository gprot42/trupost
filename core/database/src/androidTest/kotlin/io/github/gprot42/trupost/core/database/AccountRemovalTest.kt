package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.DraftAttachmentEntity
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.database.entity.SenderEntity
import io.github.gprot42.trupost.core.database.entity.SnoozeEntity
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

/** Removing an account deletes everything stored for it, and nothing belonging to other accounts. */
@RunWith(AndroidJUnit4::class)
class AccountRemovalTest {
    private lateinit var db: MailDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun msg(acct: String, n: String) = MessageEntity(
        "$acct|$n", acct, "$acct|t$n", n, "sam@x.test", null, "", "subject $n", "", n.toLong(),
        isRead = false, isStarred = false, hasAttachments = true,
    )

    private suspend fun seed(acct: String) {
        db.accountDao().insertIfAbsent(AccountEntity(acct, Provider.IMAP, "$acct@x.test", null))
        val m = msg(acct, "1")
        db.messageDao().upsertWithLabels(listOf(m), listOf(MessageLabelEntity(m.id, "INBOX")))
        db.messageDao().upsertBody(MessageBodyEntity(m.id, "<p>hi</p>", "hi", 1))
        db.messageDao().upsertAttachments(
            listOf(AttachmentEntity("${m.id}|2", m.id, "r", "notes.txt", "text/plain", 3, false, null, localPath = "/cache/$acct/notes.txt")),
        )
        db.draftDao().upsert(DraftEntity("d-$acct", acct, updatedAtMillis = 1))
        db.draftDao().insertAttachment(DraftAttachmentEntity(draftId = "d-$acct", filename = "a.pdf", mimeType = "application/pdf", path = "/files/$acct/a.pdf", sizeBytes = 1))
        db.folderStateDao().upsert(FolderStateEntity(acct, "INBOX", uidValidity = 1))
        db.pendingOpDao().enqueue(PendingOpEntity(accountId = acct, kind = "MODIFY", createdAtMillis = 1), listOf(m.id))
        db.rulesDao().upsertSnooze(SnoozeEntity(m.threadId, acct, untilMillis = 99))
        db.rulesDao().mute(m.threadId)
    }

    @Test
    fun removesAllOfOneAccountAndKeepsTheOther() = runTest {
        // "a_b" checks the muted-thread prefix match isn't a LIKE pattern ('_' would match "axb").
        seed("a_b")
        seed("axb")
        db.rulesDao().upsertSender(SenderEntity("sam@x.test", vip = true))

        assertEquals(listOf("/cache/a_b/notes.txt", "/files/a_b/a.pdf"), db.accountRemovalDao().localFiles("a_b").sorted())
        db.accountRemovalDao().deleteWithData("a_b")

        assertNull(db.accountDao().get("a_b"))
        assertNull(db.messageDao().get("a_b|1"))
        assertNull(db.messageDao().attachment("a_b|1|2"))
        assertNull(db.draftDao().get("d-a_b"))
        assertTrue(db.pendingOpDao().forAccount("a_b").isEmpty())
        assertNull(db.rulesDao().snooze("a_b|t1"))
        assertEquals(listOf("axb|t1"), db.rulesDao().mutedThreads())
        assertTrue(db.accountRemovalDao().localFiles("a_b").isEmpty())

        // The other account is untouched, and so is what you decided about people.
        assertEquals("axb@x.test", db.accountDao().get("axb")?.email)
        assertEquals(1, db.messageDao().observeThreadsWithLabel("INBOX", null, 0).first().size)
        assertEquals(1, db.pendingOpDao().forAccount("axb").size)
        assertEquals(2, db.accountRemovalDao().localFiles("axb").size)
        assertTrue(db.rulesDao().vipAddresses().contains("sam@x.test"))
    }
}
