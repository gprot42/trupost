package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Updating the app keeps your mail: version 8's data survives every later version (folders, aliases, invites, formatted drafts). */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MailDatabase::class.java)

    @Test
    fun from8ToCurrentKeepsAccountsMessagesAndDrafts() {
        helper.createDatabase(DB, 8).apply {
            execSQL("INSERT INTO accounts (id, provider, email, displayName, needsReauth, signature) VALUES ('a', 'IMAP', 'me@x.test', 'Me', 0, 'sig')")
            execSQL(
                "INSERT INTO messages (id, accountId, threadId, remoteId, fromAddress, fromName, toLine, subject, snippet, " +
                    "receivedAtMillis, isRead, isStarred, hasAttachments, ccLine, replyToLine, readReceiptRequested) " +
                    "VALUES ('a|1', 'a', 'a|t', 'r', 'sam@x.test', 'Sam', '', 'Hello', '', 1, 0, 0, 0, '', '', 0)",
            )
            execSQL("INSERT INTO drafts (id, accountId, toLine, ccLine, bccLine, subject, body, status, updatedAtMillis) VALUES ('d', 'a', '', '', '', 'Hi', '', 'DRAFT', 1)")
            close()
        }
        helper.runMigrationsAndValidate(DB, 12, true)

        val db = Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, MailDatabase::class.java, DB).build()
        try {
            runBlocking {
                val account = db.accountDao().get("a")
                assertEquals("sig", account?.signature)
                assertEquals("", account?.aliases)
                assertEquals("Hello", db.messageDao().get("a|1")?.subject)
                assertEquals(null, db.draftDao().get("d")?.draft?.fromAlias)
                assertEquals(null, db.draftDao().get("d")?.draft?.bodyHtml)
                assertEquals(0L, db.draftDao().get("d")?.draft?.uploadedAtMillis)
                assertTrue(db.folderDao().forAccount("a").isEmpty())
            }
        } finally {
            db.close()
        }
    }

    private companion object {
        const val DB = "migration-test"
    }
}
