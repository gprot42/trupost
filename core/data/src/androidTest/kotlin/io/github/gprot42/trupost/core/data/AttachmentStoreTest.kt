package io.github.gprot42.trupost.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.FileCipher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException

/** Attachments kept encrypted on the phone: unreadable as stored, readable through the app, convertible both ways. */
@RunWith(AndroidJUnit4::class)
class AttachmentStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: MailDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var store: AttachmentStore
    private val secret = ("Quarterly figures: confidential. ".repeat(4000)).toByteArray()

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, MailDatabase::class.java).allowMainThreadQueries().build()
        settings = SettingsRepository(context, db.accountDao())
        store = AttachmentStore(context, FileCipher(context), settings, db.messageDao())
        store.root.deleteRecursively()
        settings.setEncryptAttachments(true)
    }

    @After
    fun tearDown() = runBlocking {
        settings.setEncryptAttachments(false)
        store.root.deleteRecursively()
        db.close()
    }

    @Test
    fun storedEncryptedAndReadBackWhole() = runBlocking {
        val file = store.save(File(store.root, "t1"), "figures.txt", secret)
        assertTrue(file.name.endsWith(".tpenc"))
        assertFalse("plain text on disk", String(file.readBytes(), Charsets.ISO_8859_1).contains("confidential"))
        assertArrayEquals(secret, store.bytes(file))
        assertEquals("figures.txt", store.name(file))
    }

    /** Viewers jump around in a file; the descriptor must give the right bytes at any position. */
    @Test
    fun theDescriptorSeeks() = runBlocking {
        val file = store.save(File(store.root, "t2"), "figures.txt", secret)
        store.descriptor(file).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { channel ->
                assertEquals(secret.size.toLong(), channel.size())
                val buffer = java.nio.ByteBuffer.allocate(100)
                channel.read(buffer, 50_000)
                assertArrayEquals(secret.copyOfRange(50_000, 50_100), buffer.array())
            }
        }
    }

    @Test
    fun anotherAppReadsThroughTheProvider() = runBlocking {
        val file = store.save(File(store.root, "t3"), "figures.txt", secret)
        val uri = store.uriFor(file)
        assertEquals("content", uri.scheme)
        val read = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertArrayEquals(secret, read)
        assertEquals("text/plain", context.contentResolver.getType(uri))
    }

    @Test
    fun theProviderServesNothingElse() {
        val outside = File(context.filesDir, "elsewhere.tpenc").apply { writeText("x") }
        try {
            val sneaky = VaultProvider.uriFor(context, "../../files/elsewhere.tpenc")
            assertThrows(FileNotFoundException::class.java) { context.contentResolver.openInputStream(sneaky) }
        } finally {
            outside.delete()
        }
    }

    @Test
    fun previewsDrawFromEncryptedFiles() = runBlocking {
        val png = ByteArrayOutputStream().also {
            Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val file = store.save(File(store.root, "t4"), "photo.png", png)
        val mail = MailRepository(db.accountDao(), db.messageDao(), EngineRegistry(emptySet()), store)
        val previews = AttachmentPreviews(context, mail, settings, store)
        val picture = previews.load(Attachment("p", MessageId("m"), "photo.png", "image/png", png.size.toLong(), false, file.absolutePath), fetch = false)
        assertNotNull(picture)
        assertEquals(Color.GREEN, picture!!.getPixel(5, 5))
        // And PDFs, which need a descriptor that seeks.
        val pdf = File(context.cacheDir, "plain.pdf")
        android.graphics.pdf.PdfDocument().apply { finishPage(startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(200, 300, 1).create())); writeTo(pdf.outputStream()); close() }
        val stored = store.save(File(store.root, "t5"), "doc.pdf", pdf.readBytes())
        pdf.delete()
        store.descriptor(stored).use { PdfRenderer(it).use { r -> assertEquals(1, r.pageCount) } }
    }

    @Test
    fun switchingConvertsWhatIsAlreadyThere() = runBlocking {
        settings.setEncryptAttachments(false)
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@example.test", null))
        db.messageDao().upsertWithLabels(
            listOf(
                MessageEntity(
                    id = "m", accountId = "a", threadId = "t", remoteId = "r", fromAddress = "x@example.test", fromName = null,
                    toLine = "", subject = "s", snippet = "", receivedAtMillis = 1, isRead = true, isStarred = false, hasAttachments = true,
                ),
            ),
            listOf(MessageLabelEntity("m", "INBOX")),
        )
        db.messageDao().saveBody(MessageBodyEntity("m", null, "body", fetchedAtMillis = 1), listOf(AttachmentEntity("m|1", "m", "1", "figures.txt", "text/plain", 1, false, null)))
        val plain = store.save(File(store.root, "t6"), "figures.txt", secret)
        db.messageDao().setAttachmentPath("m|1", plain.absolutePath)

        val orphan = File(store.root, "gone/old.txt").apply { parentFile?.mkdirs(); writeText("left behind") }
        assertEquals(1, store.convertAll(encrypt = true))
        assertFalse("a plain copy outlived the switch", orphan.exists())
        val encrypted = File(db.messageDao().attachment("m|1")!!.localPath!!)
        assertTrue(encrypted.name.endsWith(".tpenc"))
        assertFalse(plain.exists())
        assertArrayEquals(secret, store.bytes(encrypted))

        assertEquals(1, store.convertAll(encrypt = false))
        val back = File(db.messageDao().attachment("m|1")!!.localPath!!)
        assertEquals("figures.txt", back.name)
        assertFalse(encrypted.exists())
        assertArrayEquals(secret, back.readBytes())
    }
}
