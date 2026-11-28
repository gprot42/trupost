package io.github.gprot42.trupost.core.data

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.mime.Mbox
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.MessageId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

/**
 * Exports mail to an mbox file you choose. Each message is fetched from the server exactly as it is stored there,
 * so attachments, encryption and signatures come out intact. Only mail kept on this phone is included (how far
 * back is set in Settings → Sync and storage).
 */
class MailExport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageDao: MessageDao,
    private val mail: MailRepository,
) {
    data class Progress(val done: Int, val total: Int, val failed: Int)

    /** How many messages [export] would write. */
    suspend fun count(accountId: AccountId, labelId: String?): Int = messageDao.forExport(accountId.value, labelId).size

    /**
     * Writes the account's messages (in [labelId], or all) to [target]. [onProgress] is called after each one.
     * Messages the server no longer has, or won't give, are counted in [Progress.failed] and left out.
     */
    suspend fun export(accountId: AccountId, labelId: String?, target: Uri, onProgress: (Progress) -> Unit): Progress =
        withContext(Dispatchers.IO) {
            val messages = messageDao.forExport(accountId.value, labelId)
            var failed = 0
            val stream = context.contentResolver.openOutputStream(target, "w") ?: throw IOException("can't write there")
            stream.buffered().use { out ->
                val box = Mbox(out)
                messages.forEachIndexed { i, m ->
                    coroutineContext.ensureActive()
                    val raw = runCatching { mail.rawMessage(MessageId(m.id)) }
                        .onFailure { MailLog.w(TAG, "couldn't fetch a message to export", it) }
                        .getOrNull()
                    if (raw == null) failed++ else box.add(raw, m.fromAddress, Instant.ofEpochMilli(m.receivedAtMillis))
                    onProgress(Progress(i + 1, messages.size, failed))
                }
            }
            Progress(messages.size, messages.size, failed)
        }

    private companion object {
        const val TAG = "MailExport"
    }
}
