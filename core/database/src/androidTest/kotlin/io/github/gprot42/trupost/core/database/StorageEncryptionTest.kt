package io.github.gprot42.trupost.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Switching encryption of stored mail on and off keeps every message, and the search index, intact. */
@RunWith(AndroidJUnit4::class)
class StorageEncryptionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun clean() {
        if (StorageEncryption.isEncrypted(context)) runCatching { StorageEncryption.convert(context, encrypt = false) }
        context.deleteDatabase(StorageEncryption.DATABASE_NAME)
    }

    private fun open(): MailDatabase = Room.databaseBuilder(context, MailDatabase::class.java, StorageEncryption.DATABASE_NAME)
        .apply { StorageEncryption.openHelperFactory(context)?.let(::openHelperFactory) }
        .allowMainThreadQueries()
        .build()

    private fun message(id: String, subject: String) = MessageEntity(
        id = id, accountId = "a", threadId = "t-$id", remoteId = id, fromAddress = "alice@example.org", fromName = "Alice",
        toLine = "me@example.org", subject = subject, snippet = "", receivedAtMillis = 1_000, isRead = false,
        isStarred = false, hasAttachments = false,
    )

    @Test
    fun encryptsAndDecryptsWithoutLosingMailOrSearch() = runTest {
        open().apply {
            accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@example.org", null))
            messageDao().upsertWithLabels(
                listOf(message("m1", "Quarterly budget"), message("m2", "Holiday photos")),
                listOf(MessageLabelEntity("m1", "INBOX"), MessageLabelEntity("m2", "INBOX")),
            )
            close()
        }
        val plainBytes = context.getDatabasePath(StorageEncryption.DATABASE_NAME).readBytes()
        assertFalse(StorageEncryption.isEncrypted(context))
        assertTrue(String(plainBytes, Charsets.ISO_8859_1).contains("Quarterly budget"))

        StorageEncryption.convert(context, encrypt = true)
        assertTrue(StorageEncryption.isEncrypted(context))
        val encryptedBytes = context.getDatabasePath(StorageEncryption.DATABASE_NAME).readBytes()
        assertFalse("the subject must not be readable in the file", String(encryptedBytes, Charsets.ISO_8859_1).contains("Quarterly budget"))
        open().apply {
            assertEquals(listOf("m1"), messageDao().searchLocal("\"budget\"*").map { it.id })
            assertEquals(2, messageDao().inboxAfter(0).size)
            close()
        }

        StorageEncryption.convert(context, encrypt = false)
        assertFalse(StorageEncryption.isEncrypted(context))
        open().apply {
            assertEquals(listOf("m2"), messageDao().searchLocal("\"photos\"*").map { it.id })
            close()
        }
    }

    @Test
    fun convertingToTheStateItIsAlreadyInChangesNothing() {
        open().apply { openHelper.writableDatabase; close() }
        val before = context.getDatabasePath(StorageEncryption.DATABASE_NAME).readBytes()
        StorageEncryption.convert(context, encrypt = false)
        assertTrue(before.contentEquals(context.getDatabasePath(StorageEncryption.DATABASE_NAME).readBytes()))
    }
}
