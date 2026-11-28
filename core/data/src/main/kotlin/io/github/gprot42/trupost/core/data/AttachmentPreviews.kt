package io.github.gprot42.trupost.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.model.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Small pictures of attachments: photos, and the first page of PDFs. Everything is drawn on the phone with
 * Android's own image decoder and PDF renderer; nothing is sent anywhere to make a preview.
 *
 * A file is only downloaded for a preview when the "download attachments" setting allows it on this network
 * (or when you tap Preview). Previews are kept in memory only, never written to storage.
 */
@Singleton
class AttachmentPreviews @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mail: MailRepository,
    private val settings: SettingsRepository,
    private val store: AttachmentStore,
) {
    enum class Kind { IMAGE, PDF }

    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** One decode at a time: they are memory-hungry, and a long thread can ask for many at once. */
    private val decoding = Semaphore(1)

    /** Already drawn this session. */
    fun cached(attachment: Attachment): Bitmap? = cache.get(attachment.id)

    /** Whether this file is a kind we can draw, and small enough to be worth fetching for a preview. */
    fun canPreview(attachment: Attachment): Boolean {
        val kind = kindOf(attachment.mimeType, attachment.filename) ?: return false
        return attachment.sizeBytes <= if (kind == Kind.PDF) MAX_PDF_BYTES else MAX_IMAGE_BYTES
    }

    /** Whether previews may download files by themselves: the attachment setting, and the network now. */
    suspend fun mayFetchByItself(): Boolean = when (settings.current().attachmentDownload) {
        AttachmentDownload.ON_TAP -> false
        AttachmentDownload.WIFI -> isUnmetered()
        AttachmentDownload.ALWAYS -> true
    }

    /**
     * The preview, or null when it can't be drawn. A file not yet on the phone is downloaded only with [fetch];
     * otherwise null is returned and nothing goes over the network.
     */
    suspend fun load(attachment: Attachment, fetch: Boolean): Bitmap? {
        cache.get(attachment.id)?.let { return it }
        val kind = kindOf(attachment.mimeType, attachment.filename)?.takeIf { canPreview(attachment) } ?: return null
        val local = attachment.localPath?.let(::File)?.takeIf { it.exists() }
        val file = local ?: if (fetch) runCatching { mail.attachmentFile(attachment.id) }.getOrNull() else null
        return file?.let { decode(kind, it) }?.also { cache.put(attachment.id, it) }
    }

    private suspend fun decode(kind: Kind, file: File): Bitmap? = decoding.withPermit {
        withContext(Dispatchers.IO) {
            try {
                if (kind == Kind.PDF) pdfFirstPage(file) else image(file)
            } catch (e: IOException) {
                MailLog.w(TAG, "no preview", e)
                null
            } catch (e: SecurityException) {
                MailLog.w(TAG, "no preview (password-protected?)", e)
                null
            } catch (e: java.security.GeneralSecurityException) {
                MailLog.w(TAG, "no preview (the stored file didn't decrypt)", e)
                null
            } catch (e: IllegalArgumentException) {
                MailLog.w(TAG, "no preview", e)
                null
            } catch (e: OutOfMemoryError) {
                MailLog.w(TAG, "no preview (too big)", e)
                null
            }
        }
    }

    /** Decoded from memory, so an encrypted file is never written out plain. */
    private fun image(file: File): Bitmap? {
        val bytes = store.input(file).use { it.readBytes() }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height))
                // Plain memory, not graphics memory: a preview is small and is drawn once.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                null
            } else {
                val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }
        }
    }

    private fun pdfFirstPage(file: File): Bitmap? =
        store.descriptor(file).use { fd ->
            PdfRenderer(fd).use { renderer ->
                if (renderer.pageCount == 0) return null
                renderer.openPage(0).use { page ->
                    val scale = TARGET_PIXELS.toFloat() / maxOf(page.width, page.height, 1)
                    val width = (page.width * scale).toInt().coerceIn(1, TARGET_PIXELS)
                    val height = (page.height * scale).toInt().coerceIn(1, TARGET_PIXELS)
                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                        // PDF pages are transparent where nothing is printed; paper is white.
                        it.eraseColor(Color.WHITE)
                        page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }

    private fun isUnmetered(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    companion object {
        private const val TAG = "Previews"
        private const val CACHE_BYTES = 24 * 1024 * 1024
        private const val TARGET_PIXELS = 480
        const val MAX_IMAGE_BYTES = 8L * 1024 * 1024
        const val MAX_PDF_BYTES = 10L * 1024 * 1024

        /** Image types Android can decode; SVG and the like are left alone. */
        private val IMAGE_TYPES = setOf(
            "image/jpeg", "image/jpg", "image/pjpeg", "image/png", "image/gif", "image/webp", "image/bmp",
            "image/heic", "image/heif", "image/avif",
        )
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")

        fun kindOf(mimeType: String, filename: String): Kind? {
            val type = mimeType.substringBefore(';').trim().lowercase()
            val ext = filename.substringAfterLast('.', "").lowercase()
            return when {
                type == "application/pdf" || ext == "pdf" -> Kind.PDF
                type in IMAGE_TYPES -> Kind.IMAGE
                // Mail programs often label everything application/octet-stream; trust a plain image name then.
                type == "application/octet-stream" && ext in IMAGE_EXTENSIONS -> Kind.IMAGE
                else -> null
            }
        }

        /** The power of two that brings the longer side down to about the preview size. */
        fun sampleSize(width: Int, height: Int): Int {
            var sample = 1
            while (maxOf(width, height) / (sample * 2) >= TARGET_PIXELS) sample *= 2
            return sample
        }
    }
}
