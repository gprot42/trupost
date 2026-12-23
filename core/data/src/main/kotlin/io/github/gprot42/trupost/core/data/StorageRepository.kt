package io.github.gprot42.trupost.core.data

import android.content.Context
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.MessageDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** What the app keeps on the phone, in bytes. */
data class StorageUsage(
    /** Messages, their text and the search index. */
    val mail: Long = 0,
    /** Attachment files that were opened or downloaded ahead of time. */
    val attachments: Long = 0,
    /** Everything else: drafts being written, caches. */
    val other: Long = 0,
) {
    val total: Long get() = mail + attachments + other
}

/**
 * How much space the app uses, and getting some of it back. Only downloaded attachment files are ever removed:
 * they are copies, the originals stay on the mail server and download again when opened. Mail itself is trimmed
 * by the "download mail from the last…" setting, never here.
 */
@Singleton
class StorageRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageDao: MessageDao,
    private val settings: SettingsRepository,
    private val store: AttachmentStore,
) {
    private var lastTidy = 0L

    suspend fun usage(): StorageUsage = withContext(Dispatchers.IO) {
        val attachments = size(attachmentsDir)
        val mail = size(context.getDatabasePath("x").parentFile)
        val other = size(context.cacheDir) - attachments + size(context.filesDir)
        StorageUsage(mail = mail, attachments = attachments, other = other.coerceAtLeast(0))
    }

    /** Removes downloaded attachment files of mail older than [days] days, or all of them when [days] is 0. */
    suspend fun removeDownloads(days: Int = 0): Int = withContext(Dispatchers.IO) {
        val before = if (days <= 0) Long.MAX_VALUE else System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
        val files = messageDao.downloadedFilesBefore(before)
        if (days <= 0) store.clearOpened()
        files.forEach { f ->
            val file = File(f.path)
            // Only ever inside the app's own attachment folder, whatever the database says.
            if (file.canonicalPath.startsWith(attachmentsDir.canonicalPath + File.separator)) {
                file.delete()
                file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete()
            }
        }
        files.map { it.id }.chunked(SQL_CHUNK).forEach { messageDao.forgetDownloadedFiles(it) }
        if (files.isNotEmpty()) MailLog.i(TAG, "removed ${files.size} downloaded attachment file(s)")
        files.size
    }

    /** Applies "keep downloaded attachments for…". Called after syncs; does the work a few times a day at most. */
    suspend fun tidy() {
        store.clearOpened(before = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(OPENED_KEPT_HOURS))
        val days = settings.current().attachmentKeepDays
        val now = System.currentTimeMillis()
        if (days <= 0 || now - lastTidy < TIDY_EVERY_MS) return
        lastTidy = now
        runCatching { removeDownloads(days) }.onFailure { MailLog.w(TAG, "tidy failed", it) }
    }

    private val attachmentsDir get() = File(context.cacheDir, "attachments")

    private fun size(dir: File?): Long = dir?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    private companion object {
        const val TAG = "Storage"
        const val SQL_CHUNK = 200

        /** Long enough to finish with a file opened from an encrypted message. */
        const val OPENED_KEPT_HOURS = 1L
        val TIDY_EVERY_MS = TimeUnit.HOURS.toMillis(6)
    }
}
