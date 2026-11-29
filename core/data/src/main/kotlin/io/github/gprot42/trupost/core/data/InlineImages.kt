package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.MessageDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pictures a message shows inside its text (`<img src="cid:…">`): read from the message's own parts, fetched
 * from your mail provider if they aren't on the phone yet (never from anywhere else), and handed to the message
 * view as data, since the locked-down view can't open files or the network.
 */
@Singleton
class InlineImages @Inject constructor(
    private val messageDao: MessageDao,
    private val mail: MailRepository,
    private val store: AttachmentStore,
) {
    /** Content-ID → `data:` URI, for the message's pictures. Missing ones are left out (they show as broken). */
    suspend fun forMessage(messageId: String): Map<String, String> = withContext(Dispatchers.IO) {
        val parts = messageDao.getWithDetails(messageId)?.attachments.orEmpty()
            .filter { it.contentId != null && it.mimeType.lowercase() in SHOWN && it.sizeBytes <= MAX_BYTES }
        parts.mapNotNull { part ->
            try {
                val file = part.localPath?.let(::File)?.takeIf { it.exists() } ?: mail.attachmentFile(part.id)
                val data = "data:${part.mimeType.lowercase()};base64," + Base64.getEncoder().encodeToString(store.bytes(file))
                part.contentId!!.trim().removePrefix("<").removeSuffix(">") to data
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // one picture failing leaves the rest
                MailLog.w(TAG, "inline picture unavailable", e)
                null
            }
        }.toMap()
    }

    private companion object {
        const val TAG = "InlineImages"

        /** Pictures only, and not SVG: an image that can carry markup has no place inside a message. */
        val SHOWN = setOf("image/png", "image/jpeg", "image/jpg", "image/gif", "image/webp")
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}
