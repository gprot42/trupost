package io.github.gprot42.trupost.providers.imap

import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.Flow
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
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.FolderEditing
import io.github.gprot42.trupost.core.sync.FolderExistsException
import io.github.gprot42.trupost.core.sync.FolderNotEmptyException
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.ServerFilter
import io.github.gprot42.trupost.core.sync.ServerFilterAction
import io.github.gprot42.trupost.core.sync.ServerFilters
import io.github.gprot42.trupost.core.sync.ServerBlocking
import io.github.gprot42.trupost.core.sync.RemoteDraft
import io.github.gprot42.trupost.core.sync.RemoteFolder
import io.github.gprot42.trupost.core.sync.ServerDrafts
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.SyncResult
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.Flags
import jakarta.mail.FolderNotFoundException
import jakarta.mail.SendFailedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/**
 * IMAP/SMTP engine. IMAP has folders and per-folder UIDs, not labels and stable IDs, so:
 * - INBOX, Sent and Trash are synced and become the INBOX/SENT/TRASH labels; \Seen and \Flagged become UNREAD/STARRED.
 * - A message's server location is kept in `remoteId` (see [ImapRef]); its local ID never changes, even when moved.
 * - Archive = move to the Archive folder. Threads are rebuilt from References/In-Reply-To.
 */
@Singleton
class ImapEngine @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val folderStateDao: FolderStateDao,
    private val tokenStore: TokenStore,
    private val sieve: ImapSieve,
) : MailEngine, ServerDrafts, FolderEditing, ServerFilters, ServerBlocking {

    override val provider = Provider.IMAP

    override suspend fun initialSync(account: Account, window: Duration) {
        sync(account, window)
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult = sync(account, window)

    private suspend fun sync(account: Account, window: Duration): SyncResult = withClient(account) { c, _ ->
        val roles = c.roles()
        val since = Date(System.currentTimeMillis() - window.toMillis())
        var changed = 0
        var removed = 0
        listOfNotNull(
            roles.inbox to SystemLabels.INBOX,
            roles.sent?.to(SystemLabels.SENT),
            roles.trash?.to(SystemLabels.TRASH),
            // Cheap with CONDSTORE (one STATUS each when nothing changed), and Archive and Spam are where mail goes.
            roles.archive?.to(SystemLabels.ARCHIVE),
            roles.spam?.to(SystemLabels.SPAM),
        ).forEach { (folder, label) ->
            val (c1, r1) = syncFolder(account, c, folder, label, since)
            changed += c1
            removed += r1
        }
        SyncResult(changed = changed, removed = removed, cursor = null)
    }

    private suspend fun syncFolder(account: Account, c: ImapClient, folder: String, label: String, since: Date): Pair<Int, Int> {
        val acct = account.id.value
        val status = c.status(folder)
        val state = folderStateDao.get(acct, folder)
        val plan = FolderSyncPlan.decide(state, status)
        MailLog.d(TAG, "sync $folder: $plan")
        if (plan == FolderSyncPlan.Unchanged) return 0 to 0
        val pending = pendingOpDao.pendingMessageIds(acct).toSet()
        var removed = 0

        val fresh = if (plan == FolderSyncPlan.Full) {
            state?.uidValidity?.let { old ->
                val stale = messageDao.remoteIdsWithPrefix(acct, ImapRef.folderPrefix(folder, old))
                stale.chunked(SQL_CHUNK).forEach { messageDao.deleteByRemoteIds(acct, it) }
            }
            c.headers(folder, c.uidsSince(folder, since))
        } else {
            val known = messageDao.remoteIdsWithPrefix(acct, ImapRef.folderPrefix(folder, status.uidValidity))
                .mapNotNull(ImapRef::decode)
            val changes = if (plan is FolderSyncPlan.ChangedSince) {
                c.changesSince(folder, status.uidValidity, plan.modSeq, known.map { it.uid })
            } else {
                val flags = c.flags(folder, known.map { it.uid })
                FolderChanges(flags, known.map { it.uid }.filter { it !in flags }.toSet())
            }
            removed = applyServerChanges(acct, known, changes, pending)
            val uidNext = state?.uidNext ?: 1
            if (status.uidNext > uidNext) c.headersFrom(folder, uidNext) else emptyList()
        }
        store(account, folder, status.uidValidity, label, fresh, pending)
        folderStateDao.upsert(FolderStateEntity(acct, folder, status.uidValidity, status.uidNext, status.highestModSeq))
        return fresh.size to removed
    }

    /** Applies read/star changes from the server and removes messages that are gone. Returns how many were removed. */
    private suspend fun applyServerChanges(
        acct: String,
        known: List<ImapRef>,
        changes: FolderChanges,
        pending: Set<String>,
    ): Int {
        val touched = known.filter { it.uid in changes.flags || it.uid in changes.vanished }
        if (touched.isEmpty()) return 0
        val rows = touched.map { it.encode() }.chunked(SQL_CHUNK).flatMap { messageDao.findByRemoteIds(acct, it) }
            .filter { it.id !in pending }
        val byRef = rows.associateBy { it.remoteId }
        val gone = touched.filter { it.uid in changes.vanished }.mapNotNull { byRef[it.encode()]?.id }
        gone.chunked(SQL_CHUNK).forEach { messageDao.delete(it) }

        val markRead = mutableListOf<String>()
        val markUnread = mutableListOf<String>()
        val star = mutableListOf<String>()
        val unstar = mutableListOf<String>()
        for (ref in touched) {
            val (seen, flagged) = changes.flags[ref.uid] ?: continue
            val row = byRef[ref.encode()] ?: continue
            if (row.isRead != seen) (if (seen) markRead else markUnread) += row.id
            if (row.isStarred != flagged) (if (flagged) star else unstar) += row.id
        }
        messageDao.applyLabelChange(markRead, emptySet(), setOf(SystemLabels.UNREAD))
        messageDao.applyLabelChange(markUnread, setOf(SystemLabels.UNREAD), emptySet())
        messageDao.applyLabelChange(star, setOf(SystemLabels.STARRED), emptySet())
        messageDao.applyLabelChange(unstar, emptySet(), setOf(SystemLabels.STARRED))
        return gone.size
    }

    private suspend fun store(account: Account, folder: String, uidValidity: Long, label: String, messages: List<ImapMessage>, pending: Set<String>) {
        if (messages.isEmpty()) return
        val acct = account.id.value
        val refs = messages.map { ImapRef(folder, uidValidity, it.uid).encode() }
        val existing = refs.chunked(SQL_CHUNK).flatMap { messageDao.findByRemoteIds(acct, it) }.associateBy { it.remoteId }
        // Messages we moved here without learning their new UID: adopt them by Message-ID instead of duplicating.
        val movedHere = messageDao.findByRemoteIds(acct, listOf(ImapRef(folder, 0, 0).encode()))
            .filter { it.messageIdHeader != null }.associateBy { it.messageIdHeader }

        val rows = mutableListOf<MessageEntity>()
        val labels = mutableListOf<MessageLabelEntity>()
        for (m in messages) {
            val ref = ImapRef(folder, uidValidity, m.uid).encode()
            val id = existing[ref]?.id ?: m.messageId?.let { movedHere[it]?.id } ?: "$acct|$ref"
            if (id in pending) continue
            rows += MessageEntity(
                id = id,
                accountId = acct,
                threadId = "$acct|t|${threadRoot(m, ref)}",
                remoteId = ref,
                fromAddress = m.from?.address.orEmpty(),
                fromName = m.from?.name,
                toLine = m.to,
                subject = m.subject,
                snippet = existing[ref]?.snippet.orEmpty(),
                receivedAtMillis = m.receivedAt,
                isRead = m.seen,
                isStarred = m.flagged,
                hasAttachments = m.hasAttachments,
                ccLine = m.cc,
                replyToLine = m.replyTo,
                messageIdHeader = m.messageId,
                referencesHeader = m.references,
                listUnsubscribe = m.listUnsubscribe,
                listUnsubscribePost = m.listUnsubscribePost,
                authResults = m.authResults,
                autocrypt = m.autocrypt,
                readReceiptRequested = m.readReceiptRequested,
            )
            labels += MessageLabelEntity(id, label)
            if (!m.seen) labels += MessageLabelEntity(id, SystemLabels.UNREAD)
            if (m.flagged) labels += MessageLabelEntity(id, SystemLabels.STARRED)
        }
        rows.chunked(SQL_CHUNK).forEach { chunk ->
            val ids = chunk.map { it.id }.toSet()
            messageDao.upsertWithLabels(chunk, labels.filter { it.messageId in ids })
        }
    }

    override suspend fun fetchBody(account: Account, messageId: MessageId) = withClient(account) { c, _ ->
        val row = messageDao.get(messageId.value) ?: return@withClient
        val ref = locate(c, row) ?: return@withClient
        val body = c.body(ref.folder, ref.uid)
        if (body == null) {
            messageDao.delete(listOf(row.id))
            return@withClient
        }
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

    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray = withClient(account) { c, _ ->
        val row = checkNotNull(messageDao.get(attachment.messageId.value)) { "message gone" }
        val stored = checkNotNull(messageDao.attachment(attachment.id)) { "attachment gone" }
        val ref = locate(c, row) ?: throw PermanentFailureException("message no longer on server")
        c.downloadPart(ref.folder, ref.uid, stored.remoteId)
    }

    override suspend fun apply(account: Account, op: PendingOp) = withClient(account) { c, _ ->
        val rows = messageDao.getMany(op.messageIds.map { it.value })
        if (rows.isEmpty()) return@withClient
        val roles = c.roles()
        when (op) {
            is PendingOp.Modify -> {
                if (SystemLabels.UNREAD in op.addLabels) setFlag(c, rows, Flags.Flag.SEEN, false)
                if (SystemLabels.UNREAD in op.removeLabels) setFlag(c, rows, Flags.Flag.SEEN, true)
                if (SystemLabels.STARRED in op.addLabels) setFlag(c, rows, Flags.Flag.FLAGGED, true)
                if (SystemLabels.STARRED in op.removeLabels) setFlag(c, rows, Flags.Flag.FLAGGED, false)
                moveTarget(op, roles)?.let { dest -> move(c, rows, c.ensureFolder(dest)) }
            }
            is PendingOp.Trash -> move(c, rows, roles.trash ?: c.ensureFolder("Trash"))
            is PendingOp.Untrash -> rows.groupBy { placeOutOfTrash(it.id, roles) }.forEach { (dest, group) -> move(c, group, c.ensureFolder(dest)) }
        }
    }

    override suspend fun send(account: Account, message: OutgoingMessage) = withClient(account) { c, config ->
        val raw = MimeBuilder.build(message)
        try {
            c.send(raw)
        } catch (e: SendFailedException) {
            throw PermanentFailureException("server rejected recipients", e)
        }
        if (config.appendSentCopy) {
            // The message is already sent; failing to file a copy must not make us resend it.
            runCatching { c.roles().sent?.let { c.append(it, raw, seen = true) } }
                .onFailure { MailLog.w(TAG, "could not save copy to Sent", it) }
        }
        Unit
    }

    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = withClient(account) { c, _ ->
        val roles = c.roles()
        val pending = pendingOpDao.pendingMessageIds(account.id.value).toSet()
        listOfNotNull(roles.inbox to SystemLabels.INBOX, roles.sent?.to(SystemLabels.SENT)).flatMap { (folder, label) ->
            val status = c.status(folder)
            val found = c.headers(folder, c.search(folder, query, SEARCH_LIMIT, filters))
            store(account, folder, status.uidValidity, label, found, pending)
            val refs = found.map { ImapRef(folder, status.uidValidity, it.uid).encode() }
            messageDao.findByRemoteIds(account.id.value, refs).map { MessageId(it.id) }
        }
    }

    /**
     * IMAP IDLE on the inbox. One connection per account, re-issued every [IDLE_ROUND_MS] (servers drop idle
     * connections after 30 minutes), reconnecting with back-off after network errors. Completes at once if the
     * server has no IDLE, and stops if the password stops working.
     */
    override suspend fun signOut(account: Account) = tokenStore.remove(account.id.value)

    override suspend fun listFolders(account: Account): List<RemoteFolder> = withClient(account) { c, _ ->
        val roles = c.roles()
        val system =
            setOfNotNull(roles.inbox, roles.sent, roles.trash, roles.archive, roles.spam, roles.drafts, "Drafts", "Outbox")
        c.folders().filter { f -> system.none { it.equals(f, ignoreCase = true) } && !f.equals("INBOX", ignoreCase = true) }
            .map { RemoteFolder(SystemLabels.FOLDER_PREFIX + it, it, isLabel = false) }
    }

    override suspend fun createFolder(account: Account, name: String): RemoteFolder = withClient(account) { c, _ ->
        val made = c.createFolder(name.trim()) ?: throw FolderExistsException(name)
        RemoteFolder(SystemLabels.FOLDER_PREFIX + made, made, isLabel = false)
    }

    /**
     * IMAP names a message by its folder's path, so the copies kept here of mail in the old folder (and folders
     * inside it) are dropped and fetched again under the new name.
     */
    override suspend fun renameFolder(account: Account, labelId: String, name: String): RemoteFolder = withClient(account) { c, _ ->
        val old = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val separator = c.separator(old)
        val renamed = c.renameFolder(old, name.trim()) ?: throw FolderExistsException(name)
        forgetFolder(account, old, separator)
        RemoteFolder(SystemLabels.FOLDER_PREFIX + renamed, renamed, isLabel = false)
    }

    override suspend fun deleteFolder(account: Account, labelId: String) = withClient(account) { c, _ ->
        val name = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val separator = c.separator(name)
        if (!c.deleteEmptyFolder(name)) throw FolderNotEmptyException()
        forgetFolder(account, name, separator)
    }

    // ---- what the server runs as mail arrives (ManageSieve), when it offers that ----

    override suspend fun autoReply(account: Account): AutoReply? = sieve.autoReply(account)

    override suspend fun setAutoReply(account: Account, reply: AutoReply) = sieve.setAutoReply(account, reply)

    override suspend fun serverFiltersAvailable(account: Account): Boolean = sieve.filtersAvailable(account)

    /** Blocked senders as a Sieve rule; only used when the account has server rules on (the app decides). */
    override suspend fun setServerBlocked(account: Account, addresses: Set<String>) {
        val trash = if (addresses.isEmpty()) null else withClient(account) { c, _ -> c.roles().trash ?: c.ensureFolder("Trash") }
        sieve.setBlocked(account, addresses, trash)
    }

    /** Archive and Trash become this server's folders for them, by name, as the server files mail by name. */
    override suspend fun setServerFilters(account: Account, filters: List<ServerFilter>) {
        // The server files into folders that exist; make Archive or Trash first if a rule needs one that doesn't.
        val needsArchive = filters.any { it.action == ServerFilterAction.ARCHIVE }
        val needsTrash = filters.any { it.action == ServerFilterAction.TRASH }
        val (archive, trash) = if (needsArchive || needsTrash) {
            withClient(account) { c, _ ->
                val roles = c.roles()
                (if (needsArchive) roles.archive ?: c.ensureFolder("Archive") else null) to (if (needsTrash) roles.trash ?: c.ensureFolder("Trash") else null)
            }
        } else {
            null to null
        }
        val resolved = filters.map { f ->
            val folder = when (f.action) {
                ServerFilterAction.MOVE -> f.folderLabelId?.takeIf { it.startsWith(SystemLabels.FOLDER_PREFIX) }?.removePrefix(SystemLabels.FOLDER_PREFIX)
                    ?: throw PermanentFailureException("a rule's folder isn't on this server")
                ServerFilterAction.ARCHIVE -> archive
                ServerFilterAction.TRASH -> trash
                ServerFilterAction.READ, ServerFilterAction.STAR -> null
            }
            SieveFilter(f.fromContains, f.subjectContains, f.toContains, f.action, folder)
        }
        sieve.setFilters(account, resolved)
    }

    private suspend fun forgetFolder(account: Account, folder: String, separator: Char) {
        val acct = account.id.value
        val stale = messageDao.remoteIdsWithPrefix(acct, "$folder${ImapRef.SEP}") + messageDao.remoteIdsWithPrefix(acct, "$folder$separator")
        stale.chunked(SQL_CHUNK).forEach { messageDao.deleteByRemoteIds(acct, it) }
    }

    override suspend fun syncLabel(account: Account, labelId: String, window: Duration) = withClient(account) { c, _ ->
        val roles = c.roles()
        val folder = when {
            labelId.startsWith(SystemLabels.FOLDER_PREFIX) -> labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
            labelId == SystemLabels.SPAM -> roles.spam
            labelId == SystemLabels.ARCHIVE -> roles.archive
            else -> null
        } ?: return@withClient
        syncFolder(account, c, folder, labelId, Date(System.currentTimeMillis() - window.toMillis()))
        Unit
    }

    override suspend fun saveDraft(account: Account, message: OutgoingMessage, replaces: String?): RemoteDraft? = withClient(account) { c, _ ->
        val folder = c.roles().drafts ?: c.ensureFolder("Drafts")
        val uid = c.append(folder, MimeBuilder.build(message), seen = true, draft = true) ?: return@withClient null
        val validity = c.status(folder).uidValidity
        // IMAP can't edit a message: the new copy is saved first, then the old one removed.
        replaces?.let { draftUid(it, validity) }?.let { old -> runCatching { c.delete(folder, listOf(old)) } }
        RemoteDraft("$validity:$uid", uid.toString())
    }

    override suspend fun deleteDraft(account: Account, remoteId: String) = withClient(account) { c, _ ->
        val folder = c.roles().drafts ?: return@withClient
        draftUid(remoteId, c.status(folder).uidValidity)?.let { c.delete(folder, listOf(it)) }
        Unit
    }

    override suspend fun listDrafts(account: Account): List<RemoteDraft>? = withClient(account) { c, _ ->
        val folder = c.roles().drafts ?: return@withClient null
        val validity = c.status(folder).uidValidity
        c.liveUids(folder).map { RemoteDraft("$validity:$it", it.toString()) }
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = withClient(account) { c, _ ->
        val row = messageDao.get(messageId.value) ?: return@withClient null
        val ref = locate(c, row) ?: return@withClient null
        c.raw(ref.folder, ref.uid)
    }

    override suspend fun fetchDraft(account: Account, remoteId: String): ByteArray? = withClient(account) { c, _ ->
        val folder = c.roles().drafts ?: return@withClient null
        draftUid(remoteId, c.status(folder).uidValidity)?.let { c.raw(folder, it) }
    }

    /** The UID in a draft's remote ID ("uidValidity:uid"), or null if the folder was rebuilt since (UIDs reassigned). */
    private fun draftUid(remoteId: String, validity: Long): Long? =
        remoteId.substringAfter(':').toLongOrNull()?.takeIf { remoteId.substringBefore(':') == validity.toString() }

    override fun inboxChanges(account: Account): Flow<Unit> = channelFlow {
        var backoff = MIN_BACKOFF_MS
        while (isActive) {
            val supported = try {
                idleSession(account) {
                    backoff = MIN_BACKOFF_MS
                    trySend(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthenticationFailedException) {
                MailLog.w(TAG, "IDLE stopped: sign-in failed", e)
                return@channelFlow
            } catch (e: Exception) {
                // Includes ReauthRequiredException: right after an account is added its settings may not all be
                // saved yet. A real sign-in problem is caught by sync, which marks the account and stops this.
                MailLog.w(TAG, "IDLE connection lost; retrying", e)
                true
            }
            if (!supported) return@channelFlow
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    /** Holds one IDLE connection until it fails or is cancelled. Returns false if the server can't IDLE. */
    private suspend fun idleSession(account: Account, onChange: () -> Unit): Boolean = coroutineScope {
        val client = withContext(Dispatchers.IO) { openClient(account).first }
        // Cancelling the collector closes the socket, which is the only way to wake a thread blocked in IDLE.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { client.close() }
            }
        }
        try {
            runInterruptible(Dispatchers.IO) {
                if (!client.supportsIdle) {
                    MailLog.i(TAG, "server has no IDLE; polling only")
                    return@runInterruptible false
                }
                MailLog.d(TAG, "IDLE started")
                while (!Thread.currentThread().isInterrupted) {
                    if (client.waitForChange(INBOX, IDLE_ROUND_MS)) {
                        MailLog.d(TAG, "IDLE: server reported a change")
                        onChange()
                    }
                }
                true
            }
        } finally {
            closer.cancel()
            withContext(NonCancellable + Dispatchers.IO) { client.close() }
        }
    }

    /** Resolves a row to a live server location, finding it by Message-ID if we moved it without learning its UID. */
    private fun locate(c: ImapClient, row: MessageEntity): ImapRef? {
        val ref = ImapRef.decode(row.remoteId) ?: return null
        if (ref.uid > 0) return ref
        val messageId = row.messageIdHeader ?: return null
        val uid = c.findByMessageId(ref.folder, messageId) ?: return null
        return ImapRef(ref.folder, c.status(ref.folder).uidValidity, uid)
    }

    /**
     * Where a label change moves messages, if anywhere: an explicit folder, Spam, the Inbox or Archive. Leaving the
     * inbox with nowhere else named means Archive. Spam and Archive are created if the server has none.
     */
    private fun moveTarget(op: PendingOp.Modify, roles: FolderRoles): String? {
        val add = op.addLabels
        add.firstOrNull { it.startsWith(SystemLabels.FOLDER_PREFIX) }?.let { return it.removePrefix(SystemLabels.FOLDER_PREFIX) }
        return when {
            SystemLabels.SPAM in add -> roles.spam ?: "Junk"
            SystemLabels.INBOX in add -> roles.inbox
            SystemLabels.ARCHIVE in add || SystemLabels.INBOX in op.removeLabels -> roles.archive ?: "Archive"
            else -> null
        }
    }

    /** The folder a message goes back to: where it was before it was deleted, if that is still known here. */
    private suspend fun placeOutOfTrash(messageId: String, roles: FolderRoles): String {
        val place = SystemLabels.placeOutOfTrash(messageDao.labelsOf(listOf(messageId)).map { it.labelId }.toSet())
        return when (place) {
            SystemLabels.INBOX -> null
            SystemLabels.SENT -> roles.sent
            SystemLabels.SPAM -> roles.spam
            SystemLabels.ARCHIVE -> roles.archive
            else -> place.removePrefix(SystemLabels.FOLDER_PREFIX)
        } ?: roles.inbox
    }

    private fun setFlag(c: ImapClient, rows: List<MessageEntity>, flag: Flags.Flag, value: Boolean) {
        rows.mapNotNull { locate(c, it) }.groupBy { it.folder }.forEach { (folder, refs) ->
            c.setFlag(folder, refs.map { it.uid }, flag, value)
        }
    }

    private suspend fun move(c: ImapClient, rows: List<MessageEntity>, dest: String) {
        val located = rows.mapNotNull { row -> locate(c, row)?.let { row to it } }.filter { (_, ref) -> ref.folder != dest }
        if (located.isEmpty()) return
        val destValidity = c.status(dest).uidValidity
        located.groupBy { it.second.folder }.forEach { (folder, group) ->
            val newUids = c.move(folder, group.map { it.second.uid }, dest)
            group.forEach { (row, ref) ->
                val newRef = newUids[ref.uid]?.let { ImapRef(dest, destValidity, it) } ?: ImapRef(dest, 0, 0)
                messageDao.updateRemoteId(row.id, newRef.encode())
            }
        }
    }

    private suspend fun openClient(account: Account): Pair<ImapClient, ImapConfig> {
        val entity = accountDao.get(account.id.value) ?: throw PermanentFailureException("account removed")
        val config = entity.serverConfig?.let(ImapConfig::fromJson) ?: throw ReauthRequiredException(account.id)
        val password = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        return ImapClient(config, password) to config
    }

    private suspend fun <T> withClient(account: Account, block: suspend (ImapClient, ImapConfig) -> T): T = withContext(Dispatchers.IO) {
        val (client, config) = openClient(account)
        try {
            block(client, config)
        } catch (e: AuthenticationFailedException) {
            throw ReauthRequiredException(account.id, e)
        } catch (e: FolderNotFoundException) {
            throw PermanentFailureException("folder missing", e)
        } finally {
            client.close()
        }
    }

    companion object {
        private const val TAG = "ImapEngine"
        private const val SQL_CHUNK = 200
        private const val SEARCH_LIMIT = 25
        private const val SNIPPET_LENGTH = 200
        private const val INBOX = "INBOX"
        private const val IDLE_ROUND_MS = 20 * 60 * 1000L
        private const val MIN_BACKOFF_MS = 15_000L
        private const val MAX_BACKOFF_MS = 5 * 60 * 1000L

        /** Thread key: the first Message-ID in References, else In-Reply-To, else the message's own ID. */
        fun threadRoot(m: ImapMessage, fallback: String): String =
            m.references?.split(Regex("""\s+"""))?.firstOrNull { it.startsWith("<") }
                ?: m.inReplyTo?.trim()?.takeIf { it.startsWith("<") }
                ?: m.messageId
                ?: fallback
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ImapModule {
    @Binds
    @IntoSet
    abstract fun bindEngine(engine: ImapEngine): MailEngine
}
