package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.AccountRemovalDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.model.ThreadSummary
import io.github.gprot42.trupost.core.common.MailLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccountRepository @Inject constructor(
    private val accountDao: AccountDao,
    private val removalDao: AccountRemovalDao,
    private val engines: EngineRegistry,
    private val settings: SettingsRepository,
    private val notifier: Notifier,
    private val store: AttachmentStore,
    private val listeners: Set<@JvmSuppressWildcards MailboxListener>,
) {
    val accounts: Flow<List<Account>> = accountDao.observeAll().map { rows -> rows.map { it.toModel() } }

    fun observe(id: AccountId): Flow<Account?> = accounts.map { list -> list.firstOrNull { it.id == id } }

    /** IMAP/SMTP connection settings as stored (JSON, no secrets), for editing them. */
    suspend fun serverConfig(id: AccountId): String? = accountDao.get(id.value)?.serverConfig

    /** Addresses you send from besides the account's own (IMAP, where the server can't tell us). One per line. */
    suspend fun setAliases(id: AccountId, aliases: List<EmailAddress>) =
        accountDao.setAliases(id.value, aliases.joinToString("\n") { a -> a.formatted() })

    /** The name people see next to your address. Blank goes back to just the address. */
    suspend fun setSenderName(id: AccountId, name: String) = accountDao.setDisplayName(id.value, name.trim().ifBlank { null })

    /**
     * Removes an account from the app: its mail, drafts, downloaded files, settings and notifications are deleted
     * from the phone, and its password or tokens are forgotten (Gmail access is also withdrawn at Google when
     * online). Mail on the server is not touched. Finishes even if the caller goes away.
     */
    suspend fun remove(id: AccountId) = withContext(NonCancellable + Dispatchers.IO) {
        val account = accountDao.get(id.value)?.toModel() ?: return@withContext
        val files = removalDao.localFiles(id.value)
        removalDao.deleteWithData(id.value)
        files.forEach { path -> runCatching { File(path).run { delete(); parentFile?.delete() } } } // parent only if now empty
        store.clearOpened()
        settings.forgetAccount(id)
        runCatching { notifier.forgetAccount(account) }.onFailure { MailLog.w(TAG, "clearing notifications failed", it) }
        listeners.forEach { l -> runCatching { l.onMailboxChanged() } }
        // Last, and bounded: Gmail's revocation is a network call and must not hold up removal.
        withTimeoutOrNull(SIGN_OUT_TIMEOUT_MS) {
            runCatching { engines.forAccount(account).signOut(account) }.onFailure { MailLog.w(TAG, "sign-out failed", it) }
        }
    }

    private companion object {
        const val TAG = "AccountRepository"
        const val SIGN_OUT_TIMEOUT_MS = 15_000L
    }
}

@Singleton
class MailRepository @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val engines: EngineRegistry,
    private val store: AttachmentStore,
) {
    /**
     * Conversations with [label] (INBOX, STARRED, SENT, TRASH…).
     * @param accountId null for the unified view across all accounts.
     */
    fun observeInbox(accountId: AccountId? = null, label: String = SystemLabels.INBOX, screen: Screen = Screen.ALL): Flow<List<ThreadSummary>> =
        messageDao.observeThreadsWithLabel(label, accountId?.value, screen.code).map { rows -> rows.map { it.toModel() } }

    /** Like [observeInbox], but every message is its own row ("group into conversations" off). */
    fun observeMessages(accountId: AccountId? = null, label: String = SystemLabels.INBOX, screen: Screen = Screen.ALL): Flow<List<ThreadSummary>> =
        messageDao.observeMessagesWithLabel(label, accountId?.value, screen.code)
            .map { rows -> rows.map { it.toModel().let { t -> t.copy(onlyMessage = t.latest.id) } } }

    /** Archived conversations: filed anywhere but the inbox, sent, spam or trash. */
    fun observeArchived(accountId: AccountId? = null): Flow<List<ThreadSummary>> =
        messageDao.observeArchived(accountId?.value).map { rows -> rows.map { it.toModel() } }

    fun observeSnoozed(accountId: AccountId? = null): Flow<List<ThreadSummary>> =
        messageDao.observeSnoozed(accountId?.value).map { rows -> rows.map { it.toModel() } }

    /** Which side of the screener to show. */
    enum class Screen(val code: Int) { ALL(0), SCREENED_IN(1), WAITING(2) }

    fun observeThread(threadId: ThreadId): Flow<List<MessageDetail>> =
        messageDao.observeThread(threadId.value).map { rows -> rows.map { it.toModel() } }

    fun observeThreadLabels(threadId: ThreadId): Flow<Set<String>> = messageDao.observeThreadLabels(threadId.value).map { it.toSet() }

    suspend fun messageDetail(id: MessageId): MessageDetail? = messageDao.getWithDetails(id.value)?.toModel()

    /** The message exactly as the server has it, or null when that isn't available (offline, gone, demo). */
    suspend fun rawMessage(id: MessageId): ByteArray? {
        val message = messageDao.get(id.value) ?: return null
        val account = accountDao.get(message.accountId)?.toModel() ?: return null
        return engines.forAccount(account).rawMessage(account, id)
    }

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

        val dir = File(store.root, "${attachmentId.hashCode().toUInt()}")
        val file = store.save(dir, safeFileName(row.filename), bytes)
        messageDao.setAttachmentPath(attachmentId, file.absolutePath)
        file
    }

    /** The attachment's content, downloaded first if need be; decrypted if it is kept encrypted. */
    suspend fun attachmentBytes(attachmentId: String): ByteArray = store.bytes(attachmentFile(attachmentId))

    suspend fun attachmentStream(attachmentId: String): java.io.InputStream = store.input(attachmentFile(attachmentId))

    /** The address another app opens the attachment by (see [AttachmentStore.uriFor]). */
    suspend fun attachmentUri(attachmentId: String): android.net.Uri = store.uriFor(attachmentFile(attachmentId))

    companion object {
        /** Strips path separators and control characters so a hostile filename can't escape the cache dir. */
        fun safeFileName(name: String): String {
            val cleaned = name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.')
            return cleaned.take(120).ifEmpty { "attachment" }
        }
    }
}
