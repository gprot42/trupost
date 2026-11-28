package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.database.entity.SnoozeEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** "Download mail from the last" pruning and attachment prefetch selection. */
@RunWith(AndroidJUnit4::class)
class SyncStorageDaoTest {
    private lateinit var db: MailDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun msg(id: String, at: Long) = MessageEntity(
        id, "a", "t-$id", id, "sam@x.test", null, "", "s", "", at, isRead = false, isStarred = false, hasAttachments = true,
    )

    private fun att(messageId: String, part: String, size: Long, inline: Boolean = false, path: String? = null) =
        AttachmentEntity("$messageId|$part", messageId, "r", "$part.pdf", "application/pdf", size, inline, null, localPath = path)

    @Test
    fun pruningKeepsRecentPendingAndSnoozedMail() = runTest {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@x.test", null))
        val rows = listOf(msg("old", 100), msg("oldPending", 100), msg("oldSnoozed", 100), msg("new", 1_000))
        db.messageDao().upsertWithLabels(rows, rows.map { MessageLabelEntity(it.id, "INBOX") })
        db.messageDao().upsertAttachments(listOf(att("old", "1", 10, path = "/cache/old.pdf"), att("new", "1", 10, path = "/cache/new.pdf")))
        db.pendingOpDao().enqueue(PendingOpEntity(accountId = "a", kind = "MODIFY", createdAtMillis = 1), listOf("oldPending"))
        db.rulesDao().upsertSnooze(SnoozeEntity("t-oldSnoozed", "a", untilMillis = 5_000))

        assertEquals(listOf("/cache/old.pdf"), db.messageDao().localFilesOlderThan("a", before = 500))
        assertEquals(1, db.messageDao().deleteOlderThan("a", before = 500))

        assertNull(db.messageDao().get("old"))
        assertNotNull(db.messageDao().get("oldPending"))
        assertNotNull(db.messageDao().get("oldSnoozed"))
        assertNotNull(db.messageDao().get("new"))
    }

    @Test
    fun prefetchPicksRecentInboxFilesNotYetDownloaded() = runTest {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@x.test", null))
        val inbox = listOf(msg("recent", 1_000), msg("tooOld", 100))
        db.messageDao().upsertWithLabels(inbox + msg("sent", 1_000), inbox.map { MessageLabelEntity(it.id, "INBOX") } + MessageLabelEntity("sent", "SENT"))
        db.messageDao().upsertAttachments(
            listOf(
                att("recent", "big", 5_000), att("recent", "small", 10), att("recent", "huge", 50_000_000),
                att("recent", "logo", 10, inline = true), att("recent", "done", 10, path = "/cache/done.pdf"),
                att("tooOld", "1", 10), att("sent", "1", 10),
            ),
        )
        val picked = db.messageDao().attachmentsToPrefetch("a", since = 500, maxBytes = 25_000_000, limit = 10).map { it.id }
        // Smallest first; not inline, not already downloaded, not over the size limit, inbox only, recent only.
        assertEquals(listOf("recent|small", "recent|big"), picked)
    }
}
