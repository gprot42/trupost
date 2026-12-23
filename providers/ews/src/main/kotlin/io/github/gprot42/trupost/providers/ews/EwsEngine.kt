package io.github.gprot42.trupost.providers.ews

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.FolderStateDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.FolderEditing
import io.github.gprot42.trupost.core.sync.FolderExistsException
import io.github.gprot42.trupost.core.sync.FolderNotEmptyException
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.ServerBlocking
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.RemoteFolder
import io.github.gprot42.trupost.core.sync.SyncResult
import io.github.gprot42.trupost.providers.imap.MimeReading
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.util.Properties
import javax.inject.Inject
import javax.inject.Singleton

/**
 * On-premises Exchange (2010 SP1 and later) over Exchange Web Services, for servers Microsoft Graph doesn't reach.
 * - Inbox, Sent Items, Deleted Items and an "Archive" folder are kept in step with SyncFolderItems, whose sync
 *   state is kept per folder; Junk and your own folders are fetched when opened.
 * - A message's EWS item ID is its `remoteId`. Exchange gives an item a new ID when it moves, so the ID is
 *   updated after each move; the local ID never changes.
 * - Bodies and attachments come from the message's MIME, read like IMAP mail.
 */
@Singleton
class EwsEngine @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val folderStateDao: FolderStateDao,
    private val tokenStore: TokenStore,
) : MailEngine, FolderEditing, ServerBlocking {

    override val provider = Provider.EXCHANGE

    /** For tests: how a client is made for an account. */
    internal var clientFor: (EwsConfig, String) -> EwsClient = { config, password -> EwsClient(config, password) }

    override suspend fun initialSync(account: Account, window: Duration) {
        sync(account, window)
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult = sync(account, window)

    private suspend fun sync(account: Account, window: Duration): SyncResult = withClient(account) { c ->
        val folders = folderLabels(account, c, createArchive = false)
        var changed = 0
        var removed = 0
        for ((folder, label) in folders.filterValues { it in SYNCED }) {
            val (ch, r) = syncFolder(account, c, folder, label, window, folders)
            changed += ch
            removed += r
        }
        SyncResult(changed, removed, cursor = null)
    }

    private suspend fun syncFolder(
        account: Account, c: EwsClient, folder: String, label: String, window: Duration, folders: Map<String, String>,
    ): Pair<Int, Int> {
        val acct = account.id.value
        val key = "sync:$label"
        var state = folderStateDao.get(acct, key)?.deltaLink
        val since = System.currentTimeMillis() - window.toMillis()
        var changed = 0
        var removed = 0
        do {
            val doc = c.call(EwsSoap.syncFolderItems(folder, state, PAGE))
            try {
                EwsSoap.check(doc)
            } catch (e: EwsException) {
                if (e.code != "ErrorInvalidSyncStateData" || state == null) throw e
                // The server forgot our place: start this folder over.
                folderStateDao.upsert(FolderStateEntity(acct, key))
                return syncFolder(account, c, folder, label, window, folders)
            }
            val page = EwsSoap.changes(doc)
            val pending = pendingOpDao.pendingMessageIds(acct).toSet()
            val gone = page.deleted.chunked(SQL_CHUNK).flatMap { messageDao.findByRemoteIds(acct, it) }.map { it.id }.filter { it !in pending }
            if (gone.isNotEmpty()) messageDao.delete(gone)
            removed += gone.size
            val known = page.changed.chunked(SQL_CHUNK).flatMap { messageDao.findByRemoteIds(acct, it) }.associateBy { it.remoteId }
            // Mail older than the sync window isn't fetched, unless it is already here and changed.
            val wanted = page.changed.filter { id -> id in known || (page.receivedAt[id] ?: Long.MAX_VALUE) >= since }
                .filter { known[it]?.id !in pending }
            changed += fetchAndStore(acct, c, wanted, folders, label)
            state = page.state
            folderStateDao.upsert(FolderStateEntity(acct, key, deltaLink = state))
        } while (!page.done)
        return changed to removed
    }

    /** The account's folders that the app gives a label of its own: EWS folder ID (or name) → label. */
    private suspend fun folderLabels(account: Account, c: EwsClient, createArchive: Boolean): Map<String, String> {
        val acct = account.id.value
        val cached = folderStateDao.get(acct, FOLDERS_KEY)?.deltaLink?.lines()?.mapNotNull { line ->
            line.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }?.toMap()
        if (cached != null && (!createArchive || SystemLabels.ARCHIVE in cached.values)) return cached
        val doc = c.call(EwsSoap.getFolders(WELL_KNOWN.map { it.first }))
        EwsSoap.check(doc, "ErrorFolderNotFound")
        val ids = EwsSoap.folders(doc).map { it.id }
        val labels = WELL_KNOWN.mapIndexedNotNull { i, (_, label) -> ids.getOrNull(i)?.let { it to label } }.toMap().toMutableMap()
        archiveFolder(c, create = createArchive)?.let { labels[it] = SystemLabels.ARCHIVE }
        folderStateDao.upsert(FolderStateEntity(acct, FOLDERS_KEY, deltaLink = labels.entries.joinToString("\n") { "${it.key}\t${it.value}" }))
        return labels
    }

    /** The top-level folder called "Archive" (Outlook's), made when archiving needs it. */
    private fun archiveFolder(c: EwsClient, create: Boolean): String? {
        val found = EwsSoap.folders(c.call(EwsSoap.findFolders())).firstOrNull { it.name.equals(ARCHIVE_NAME, ignoreCase = true) }?.id
        if (found != null || !create) return found
        val doc = c.call(EwsSoap.createFolder(ARCHIVE_NAME))
        EwsSoap.check(doc)
        return EwsSoap.folders(doc).firstOrNull()?.id
    }

    private suspend fun fetchAndStore(acct: String, c: EwsClient, ids: List<String>, folders: Map<String, String>, fallback: String?): Int {
        var stored = 0
        for (chunk in ids.chunked(GET_CHUNK)) {
            val doc = c.call(EwsSoap.getItems(chunk))
            EwsSoap.check(doc, "ErrorItemNotFound")
            stored += store(acct, EwsSoap.items(doc), folders, fallback)
        }
        return stored
    }

    private suspend fun store(acct: String, items: List<EwsItem>, folders: Map<String, String>, fallback: String?): Int {
        if (items.isEmpty()) return 0
        val existing = items.map { it.id }.chunked(SQL_CHUNK).flatMap { messageDao.findByRemoteIds(acct, it) }.associateBy { it.remoteId }
        val rows = items.map { m ->
            val old = existing[m.id]
            MessageEntity(
                id = old?.id ?: "$acct|${m.id}",
                accountId = acct,
                threadId = "$acct|t|${m.conversationId ?: m.id}",
                remoteId = m.id,
                fromAddress = m.from?.address.orEmpty(),
                fromName = m.from?.name,
                toLine = m.to,
                subject = m.subject,
                snippet = old?.snippet.orEmpty(),
                receivedAtMillis = m.receivedAtMillis,
                isRead = m.isRead,
                isStarred = m.flagged,
                hasAttachments = m.hasAttachments,
                ccLine = m.cc,
                messageIdHeader = m.internetMessageId,
                referencesHeader = m.references,
                listUnsubscribe = old?.listUnsubscribe,
                listUnsubscribePost = old?.listUnsubscribePost,
                authResults = old?.authResults,
                autocrypt = old?.autocrypt,
            )
        }
        val labels = items.zip(rows).flatMap { (m, row) ->
            val place = m.parentFolderId?.let { folders[it] } ?: fallback ?: m.parentFolderId?.let { SystemLabels.FOLDER_PREFIX + it }
            listOfNotNull(
                place?.let { MessageLabelEntity(row.id, it) },
                if (!m.isRead) MessageLabelEntity(row.id, SystemLabels.UNREAD) else null,
                if (m.flagged) MessageLabelEntity(row.id, SystemLabels.STARRED) else null,
            )
        }
        messageDao.upsertWithLabels(rows, labels)
        return rows.size
    }

    // ---- reading ----

    override suspend fun fetchBody(account: Account, messageId: MessageId) = withClient(account) { c ->
        val row = messageDao.get(messageId.value) ?: return@withClient
        val mime = mime(c, row.remoteId)
        if (mime == null) {
            messageDao.delete(listOf(row.id))
            return@withClient
        }
        val message = MimeMessage(Session.getInstance(Properties()), mime.inputStream())
        val headers = MimeReading.headers(message, uid = 0, seen = row.isRead, flagged = row.isStarred)
        headers.listUnsubscribe?.let { messageDao.setUnsubscribe(row.id, it, headers.listUnsubscribePost) }
        headers.authResults?.let { messageDao.setAuthResults(row.id, it) }
        headers.autocrypt?.let { messageDao.setAutocrypt(row.id, it) }
        val body = MimeReading.body(message)
        messageDao.saveBody(
            MessageBodyEntity(row.id, body.html, body.plainText, calendar = body.calendar, fetchedAtMillis = System.currentTimeMillis()),
            body.attachments.map {
                AttachmentEntity(
                    id = "${row.id}|${it.partPath}", messageId = row.id, remoteId = it.partPath, filename = it.filename,
                    mimeType = it.mimeType, sizeBytes = it.size, isInline = it.isInline, contentId = it.contentId,
                )
            },
        )
        val preview = (body.plainText ?: body.html?.let(HtmlSanitizer::toPlainText)).orEmpty()
            .replace(Regex("""\s+"""), " ").trim().take(SNIPPET_LENGTH)
        if (preview.isNotEmpty()) messageDao.setSnippetIfEmpty(row.id, preview)
    }

    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray = withClient(account) { c ->
        val row = checkNotNull(messageDao.get(attachment.messageId.value)) { "message gone" }
        val stored = checkNotNull(messageDao.attachment(attachment.id)) { "attachment gone" }
        val mime = mime(c, row.remoteId) ?: throw PermanentFailureException("message no longer on the server")
        MimeReading.part(MimeMessage(Session.getInstance(Properties()), mime.inputStream()), stored.remoteId)
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = withClient(account) { c ->
        messageDao.get(messageId.value)?.let { mime(c, it.remoteId) }
    }

    private fun mime(c: EwsClient, itemId: String): ByteArray? {
        val doc = c.call(EwsSoap.getMime(itemId))
        if (EwsSoap.missing(doc, listOf(itemId)).isNotEmpty()) return null
        EwsSoap.check(doc)
        return EwsSoap.mime(doc)
    }

    // ---- changes ----

    override suspend fun apply(account: Account, op: PendingOp) = withClient(account) { c ->
        val rows = messageDao.getMany(op.messageIds.map { it.value })
        if (rows.isEmpty()) return@withClient
        try {
            applyTo(account, c, op, rows)
        } catch (e: EwsException) {
            // Refused, not unreachable: asking again gets the same answer, and would hold up every later change.
            if (e.code in PASSING_ERRORS) throw e
            throw PermanentFailureException("Exchange refused the change: ${e.code}", e)
        }
    }

    private suspend fun applyTo(account: Account, c: EwsClient, op: PendingOp, rows: List<MessageEntity>) {
        val ids = rows.map { it.remoteId }
        when (op) {
            is PendingOp.Modify -> {
                if (SystemLabels.UNREAD in op.addLabels) update(c, EwsSoap.setRead(ids, read = false))
                if (SystemLabels.UNREAD in op.removeLabels) update(c, EwsSoap.setRead(ids, read = true))
                if (SystemLabels.STARRED in op.addLabels) update(c, EwsSoap.setFlag(ids, flagged = true))
                if (SystemLabels.STARRED in op.removeLabels) update(c, EwsSoap.setFlag(ids, flagged = false))
                moveTarget(account, c, op)?.let { move(c, rows, it) }
            }
            is PendingOp.Trash -> move(c, rows, "deleteditems")
            is PendingOp.Untrash -> rows.groupBy { placeOutOfTrash(account, c, it.id) }.forEach { (to, group) -> move(c, group, to) }
        }
    }

    /** The folder a message goes back to: where it was before it was deleted, if that is still known here. */
    private suspend fun placeOutOfTrash(account: Account, c: EwsClient, messageId: String): String {
        val place = SystemLabels.placeOutOfTrash(messageDao.labelsOf(listOf(messageId)).map { it.labelId }.toSet())
        return when (place) {
            SystemLabels.INBOX -> "inbox"
            SystemLabels.SENT -> "sentitems"
            SystemLabels.SPAM -> "junkemail"
            SystemLabels.ARCHIVE -> folderLabels(account, c, createArchive = false).entries.firstOrNull { it.value == place }?.key ?: "inbox"
            else -> place.removePrefix(SystemLabels.FOLDER_PREFIX)
        }
    }

    private fun update(c: EwsClient, body: String) = EwsSoap.check(c.call(body), "ErrorItemNotFound")

    /** Where a label change moves a message, if anywhere. Leaving the inbox with nowhere else named means Archive. */
    private suspend fun moveTarget(account: Account, c: EwsClient, op: PendingOp.Modify): String? {
        val add = op.addLabels
        add.firstOrNull { it.startsWith(SystemLabels.FOLDER_PREFIX) }?.let { return it.removePrefix(SystemLabels.FOLDER_PREFIX) }
        return when {
            SystemLabels.SPAM in add -> "junkemail"
            SystemLabels.INBOX in add -> "inbox"
            SystemLabels.ARCHIVE in add || SystemLabels.INBOX in op.removeLabels ->
                folderLabels(account, c, createArchive = true).entries.firstOrNull { it.value == SystemLabels.ARCHIVE }?.key
                    ?: throw PermanentFailureException("couldn't make an Archive folder")
            else -> null
        }
    }

    private suspend fun move(c: EwsClient, rows: List<MessageEntity>, to: String) {
        val ids = rows.map { it.remoteId }
        val doc = c.call(EwsSoap.move(ids, to))
        EwsSoap.check(doc, "ErrorItemNotFound")
        val moved = EwsSoap.moved(doc, ids)
        for (row in rows) moved[row.remoteId]?.let { messageDao.updateRemoteId(row.id, it) }
    }

    override suspend fun send(account: Account, message: OutgoingMessage) = withClient(account) { c ->
        val mime = MimeBuilder.build(message.copy(bcc = emptyList()))
        val doc = c.call(EwsSoap.send(mime, message.bcc))
        try {
            EwsSoap.check(doc)
        } catch (e: EwsException) {
            // A refused recipient or a message too large won't go through on a retry either.
            if (e.code in PERMANENT_SEND_ERRORS) throw PermanentFailureException("Exchange refused the message: ${e.code}", e)
            throw e
        }
    }

    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = withClient(account) { c ->
        if (query.isBlank()) return@withClient emptyList()
        val folders = folderLabels(account, c, createArchive = false)
        val doc = c.call(EwsSoap.search(folders.filterValues { it in SYNCED }.keys.toList(), query.trim(), SEARCH_LIMIT))
        EwsSoap.check(doc)
        val ids = EwsSoap.itemIds(doc)
        fetchAndStore(account.id.value, c, ids, folders, fallback = null)
        messageDao.findByRemoteIds(account.id.value, ids).sortedByDescending { it.receivedAtMillis }.map { MessageId(it.id) }
    }

    // ---- folders ----

    override suspend fun listFolders(account: Account): List<RemoteFolder> = withClient(account) { c ->
        val system = folderLabels(account, c, createArchive = false).keys
        EwsSoap.folders(c.call(EwsSoap.findFolders()))
            .filter { it.id !in system && (it.folderClass == null || it.folderClass == "IPF.Note") && it.name.isNotBlank() }
            .filterNot { it.name.equals(ARCHIVE_NAME, ignoreCase = true) }
            .map { RemoteFolder(SystemLabels.FOLDER_PREFIX + it.id, it.name, isLabel = false) }
            .sortedBy { it.name.lowercase() }
    }

    override suspend fun syncLabel(account: Account, labelId: String, window: Duration) = withClient(account) { c ->
        val folders = folderLabels(account, c, createArchive = false)
        val folder = when {
            labelId.startsWith(SystemLabels.FOLDER_PREFIX) -> labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
            labelId == SystemLabels.SPAM -> "junkemail"
            else -> folders.entries.firstOrNull { it.value == labelId }?.key
        } ?: return@withClient
        val doc = c.call(EwsSoap.findRecent(folder, System.currentTimeMillis() - window.toMillis(), LABEL_FETCH))
        EwsSoap.check(doc)
        fetchAndStore(account.id.value, c, EwsSoap.itemIds(doc), folders, fallback = labelId)
        Unit
    }

    override suspend fun createFolder(account: Account, name: String): RemoteFolder = withClient(account) { c ->
        val doc = c.call(EwsSoap.createFolder(name.trim()))
        folderCheck(doc, name)
        val id = EwsSoap.folders(doc).firstOrNull()?.id ?: throw PermanentFailureException("Exchange gave the folder no ID")
        RemoteFolder(SystemLabels.FOLDER_PREFIX + id, name.trim(), isLabel = false)
    }

    override suspend fun renameFolder(account: Account, labelId: String, name: String): RemoteFolder = withClient(account) { c ->
        folderCheck(c.call(EwsSoap.renameFolder(labelId.removePrefix(SystemLabels.FOLDER_PREFIX), name.trim())), name)
        RemoteFolder(labelId, name.trim(), isLabel = false)
    }

    override suspend fun deleteFolder(account: Account, labelId: String) = withClient(account) { c ->
        val id = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val info = c.call(EwsSoap.getFolders(listOf(id)))
        EwsSoap.check(info, "ErrorItemNotFound", "ErrorFolderNotFound")
        val folder = EwsSoap.folders(info).firstOrNull() ?: return@withClient
        if (folder.total > 0 || folder.children > 0) throw FolderNotEmptyException()
        EwsSoap.check(c.call(EwsSoap.deleteFolder(id)), "ErrorItemNotFound", "ErrorFolderNotFound")
    }

    private fun folderCheck(doc: org.w3c.dom.Document, name: String) = try {
        EwsSoap.check(doc)
    } catch (e: EwsException) {
        if (e.code == "ErrorFolderExists") throw FolderExistsException(name)
        throw PermanentFailureException("Exchange refused: ${e.code}", e)
    }

    // ---- blocked senders ----

    override suspend fun setServerBlocked(account: Account, addresses: Set<String>) = withClient(account) { c ->
        val rules = c.call(EwsSoap.getInboxRules(account.email)).also { EwsSoap.check(it) }.let(EwsSoap::inboxRules)
        val ours = rules.filterValues { it.startsWith(EwsSoap.BLOCK_RULE_PREFIX) }
            .entries.associate { (id, name) -> name.removePrefix(EwsSoap.BLOCK_RULE_PREFIX).lowercase() to id }
        val add = addresses - ours.keys
        val remove = ours.filterKeys { it !in addresses }.values
        if (add.isEmpty() && remove.isEmpty()) return@withClient
        val doc = c.call(EwsSoap.updateBlockRules(add, remove))
        try {
            EwsSoap.check(doc)
        } catch (e: EwsException) {
            if (e.code == "ErrorOutlookRuleBlobExists") throw PermanentFailureException("rules made in desktop Outlook would be lost", e)
            throw e
        }
    }

    // ---- out of office ----

    override suspend fun autoReply(account: Account): AutoReply = withClient(account) { c ->
        val doc = c.call(EwsSoap.getOof(account.email))
        EwsSoap.check(doc)
        val oof = EwsSoap.oof(doc)
        AutoReply(oof.enabled, subject = "", message = HtmlSanitizer.toPlainText(oof.message).trim(), endsAtMillis = oof.endsAtMillis)
    }

    override suspend fun setAutoReply(account: Account, reply: AutoReply) = withClient(account) { c ->
        EwsSoap.check(c.call(EwsSoap.setOof(account.email, OofSettings(reply.enabled, reply.message, reply.endsAtMillis))))
    }

    override suspend fun signOut(account: Account) = tokenStore.remove(account.id.value)

    private suspend fun <T> withClient(account: Account, block: suspend (EwsClient) -> T): T = withContext(Dispatchers.IO) {
        val entity = accountDao.get(account.id.value) ?: throw PermanentFailureException("account removed")
        val config = entity.serverConfig?.let(EwsConfig::fromJson) ?: throw ReauthRequiredException(account.id)
        val password = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        try {
            block(clientFor(config, password))
        } catch (e: EwsAuthException) {
            MailLog.w(TAG, "Exchange refused the password", e)
            throw ReauthRequiredException(account.id, e)
        }
    }

    companion object {
        private const val TAG = "EwsEngine"
        private const val PAGE = 256
        private const val GET_CHUNK = 50
        private const val SQL_CHUNK = 200
        private const val SEARCH_LIMIT = 50
        private const val LABEL_FETCH = 200
        private const val SNIPPET_LENGTH = 200
        private const val ARCHIVE_NAME = "Archive"
        private const val FOLDERS_KEY = "folders"

        /** Folders every mailbox has, and their labels. Order matters: GetFolder answers in the same order. */
        private val WELL_KNOWN = listOf(
            "inbox" to SystemLabels.INBOX,
            "sentitems" to SystemLabels.SENT,
            "deleteditems" to SystemLabels.TRASH,
            "junkemail" to SystemLabels.SPAM,
        )

        /** Kept in step on every sync; Junk and your own folders only when opened. */
        private val SYNCED = setOf(SystemLabels.INBOX, SystemLabels.SENT, SystemLabels.TRASH, SystemLabels.ARCHIVE)

        /** Trouble that passes: the server is busy, moving the mailbox or out of reach of its own store. */
        private val PASSING_ERRORS = setOf(
            "Fault", "Error", "ErrorServerBusy", "ErrorInternalServerError", "ErrorInternalServerTransientError", "ErrorTimeoutExpired",
            "ErrorMailboxStoreUnavailable", "ErrorMailboxMoveInProgress", "ErrorConnectionFailed", "ErrorExceededConnectionCount",
            "ErrorTooManyObjectsOpened", "ErrorInsufficientResources", "ErrorBatchProcessingStopped", "ErrorADUnavailable", "ErrorADOperation",
        )
        private val PERMANENT_SEND_ERRORS = setOf(
            "ErrorInvalidRecipients", "ErrorMessageSizeExceeded", "ErrorSendAsDenied", "ErrorQuotaExceeded", "ErrorInvalidEmailAddress",
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class EwsModule {
    @Binds
    @IntoSet
    abstract fun bindEngine(engine: EwsEngine): MailEngine
}
