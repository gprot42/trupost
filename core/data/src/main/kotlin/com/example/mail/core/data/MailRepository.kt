package com.example.mail.core.data

import android.content.Context
import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.database.dao.MessageDao
import com.example.mail.core.database.entity.toModel
import com.example.mail.core.model.Account
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.MessageDetail
import com.example.mail.core.model.MessageId
import com.example.mail.core.model.SystemLabels
import com.example.mail.core.model.ThreadId
import com.example.mail.core.model.ThreadSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccountRepository @Inject constructor(
    private val accountDao: AccountDao,
) {
    val accounts: Flow<List<Account>> = accountDao.observeAll().map { rows -> rows.map { it.toModel() } }
}

@Singleton
class MailRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val engines: EngineRegistry,
) {
    /**
     * Conversations with [label] (INBOX, STARRED, SENT, TRASH…).
     * @param accountId null for the unified view across all accounts.
     */
    fun observeInbox(accountId: AccountId? = null, label: String = SystemLabels.INBOX, screen: Screen = Screen.ALL): Flow<List<ThreadSummary>> =
        messageDao.observeThreadsWithLabel(label, accountId?.value, screen.code).map { rows -> rows.map { it.toModel() } }

    fun observeSnoozed(accountId: AccountId? = null): Flow<List<ThreadSummary>> =
        messageDao.observeSnoozed(accountId?.value).map { rows -> rows.map { it.toModel() } }

    /** Which side of the screener to show. */
    enum class Screen(val code: Int) { ALL(0), SCREENED_IN(1), WAITING(2) }

    fun observeThread(threadId: ThreadId): Flow<List<MessageDetail>> =
        messageDao.observeThread(threadId.value).map { rows -> rows.map { it.toModel() } }

    suspend fun messageDetail(id: MessageId): MessageDetail? = messageDao.getWithDetails(id.value)?.toModel()

    /** Fetches any bodies in the thread that aren't cached yet. */
    suspend fun ensureBodies(threadId: ThreadId) {
        for (m in messageDao.getThread(threadId.value)) {
            if (messageDao.hasBody(m.id)) continue
            val account = accountDao.get(m.accountId)?.toModel() ?: continue
            engines.forAccount(account).fetchBody(account, MessageId(m.id))
        }
    }

    /**
     * Returns a local file for the attachment, downloading it on first use.
     * Files live in the app's cache dir (cleared by the OS under storage pressure; never backed up).
     */
    suspend fun attachmentFile(attachmentId: String): File = withContext(Dispatchers.IO) {
        val row = checkNotNull(messageDao.attachment(attachmentId)) { "Attachment not found" }
        row.localPath?.let(::File)?.takeIf { it.exists() }?.let { return@withContext it }

        val message = checkNotNull(messageDao.get(row.messageId)) { "Message not found" }
        val account = checkNotNull(accountDao.get(message.accountId)?.toModel()) { "Account not found" }
        val bytes = engines.forAccount(account).downloadAttachment(account, row.toModel())

        val dir = File(context.cacheDir, "attachments/${attachmentId.hashCode().toUInt()}").apply { mkdirs() }
        val file = File(dir, safeFileName(row.filename))
        file.writeBytes(bytes)
        messageDao.setAttachmentPath(attachmentId, file.absolutePath)
        file
    }

    companion object {
        /** Strips path separators and control characters so a hostile filename can't escape the cache dir. */
        fun safeFileName(name: String): String {
            val cleaned = name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.')
            return cleaned.take(120).ifEmpty { "attachment" }
        }
    }
}
