package io.github.gprot42.trupost.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Draws real files with Android's decoder and PDF renderer, and checks nothing is fetched without leave. */
@RunWith(AndroidJUnit4::class)
class AttachmentPreviewsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: MailDatabase
    private lateinit var previews: AttachmentPreviews
    private val engine = object : OpsRunnerTest.FakeEngine() {
        var downloads = 0
        override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray {
            downloads++
            error("must not download")
        }
    }
    private val dir = File(context.cacheDir, "preview-test").apply { mkdirs() }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, MailDatabase::class.java).allowMainThreadQueries().build()
        val settings = SettingsRepository(context, db.accountDao())
        val store = AttachmentStore(context, io.github.gprot42.trupost.core.security.FileCipher(context), settings, db.messageDao())
        val mail = MailRepository(db.accountDao(), db.messageDao(), EngineRegistry(setOf(engine)), store)
        previews = AttachmentPreviews(context, mail, settings, store)
    }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun attachment(id: String, file: File?, type: String, name: String) =
        Attachment(id, MessageId("m"), name, type, file?.length() ?: 1000, isInline = false, localPath = file?.absolutePath)

    @Test
    fun aLargePhotoBecomesASmallPicture() = runTest {
        val file = File(dir, "photo.png")
        Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            .compress(Bitmap.CompressFormat.PNG, 100, file.outputStream())
        val picture = previews.load(attachment("p", file, "image/png", "photo.png"), fetch = false)!!
        assertEquals(500, picture.width)
        assertEquals(Color.RED, picture.getPixel(10, 10))
        assertTrue(previews.cached(attachment("p", file, "image/png", "photo.png")) === picture)
    }

    @Test
    fun aPdfShowsItsFirstPageOnWhite() = runTest {
        val file = File(dir, "letter.pdf")
        PdfDocument().apply {
            val page = startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
            page.canvas.drawRect(0f, 0f, 100f, 100f, Paint().apply { color = Color.BLUE })
            finishPage(page)
            writeTo(file.outputStream())
            close()
        }
        val picture = previews.load(attachment("d", file, "application/pdf", "letter.pdf"), fetch = false)!!
        assertEquals(480, picture.height)
        assertEquals(Color.WHITE, picture.getPixel(picture.width - 5, picture.height - 5))
        assertEquals(Color.BLUE, picture.getPixel(5, 5))
    }

    @Test
    fun brokenFilesGiveNoPicture() = runTest {
        val file = File(dir, "broken.pdf").apply { writeText("not a pdf") }
        assertNull(previews.load(attachment("b", file, "application/pdf", "broken.pdf"), fetch = false))
    }

    @Test
    fun nothingIsDownloadedWithoutLeave() = runTest {
        assertNull(previews.load(attachment("r", null, "image/jpeg", "remote.jpg"), fetch = false))
        assertEquals(0, engine.downloads)
    }
}
