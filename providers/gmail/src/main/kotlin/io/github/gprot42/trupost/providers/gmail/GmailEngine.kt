package io.github.gprot42.trupost.providers.gmail

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.sync.FolderEditing
import io.github.gprot42.trupost.core.sync.FolderExistsException
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.ServerBlocking
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.RemoteDraft
import io.github.gprot42.trupost.core.sync.RemoteFolder
import io.github.gprot42.trupost.core.sync.ServerDrafts
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.SyncResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jsoup.parser.Parser
import retrofit2.HttpException
import java.time.Duration
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GmailEngine @Inject constructor(
    private val api: GmailApi,
    private val authorizer: GmailAuthorizer,
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val batch: GmailBatch,
    @ApplicationContext context: Context,
) : MailEngine, ServerDrafts, FolderEditing, ServerBlocking {

    override val provider = Provider.GMAIL

    /** Per account: the IDs of the Gmail filters this app made to block senders. */
    private val filterNotes = context.getSharedPreferences("gmail_block_filters", Context.MODE_PRIVATE)

    override suspend fun signOut(account: Account) {
        authorizer.revoke(account)
    }

    override suspend fun initialSync(account: Account, window: Duration) = withAuth(account) { auth ->
        // Read the history ID *before* listing so nothing that arrives mid-sync is missed.
        val startHistoryId = api.profile(auth).historyId
        val ids = mutableListOf<String>()
        var page: String? = null
        do {
            val resp = api.listMessages(auth, query = "newer_than:${window.toDays()}d", pageToken = page)
            resp.messages?.forEach { ids += it.id }
            page = resp.nextPageToken
        } while (page != null && ids.size < MAX_INITIAL_MESSAGES)

        val stored = fetchAndStore(account, auth, ids.take(MAX_INITIAL_MESSAGES))
        accountDao.updateCursor(account.id.value, startHistoryId, System.currentTimeMillis())
        MailLog.i(TAG, "initial sync stored $stored messages")
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult {
        val cursor = accountDao.get(account.id.value)?.syncCursor
            ?: return fullResync(account, window, clearFirst = false)

        return withAuth(account) { auth ->
            val historyStart = System.currentTimeMillis()
            val history = mutableListOf<History>()
            var latest = cursor
            var page: String? = null
            try {
                do {
                    val resp = api.listHistory(auth, startHistoryId = cursor, pageToken = page)
                    resp.history?.let(history::addAll)
                    resp.historyId?.let { latest = it }
                    page = resp.nextPageToken
                } while (page != null)
            } catch (e: HttpException) {
                // 404: the start history ID is too old (Gmail keeps roughly a week). Start over.
                if (e.code() == 404) return@withAuth fullResync(account, window, clearFirst = true)
                throw e
            }

            SyncTiming.note("gmail history ${System.currentTimeMillis() - historyStart}ms entries=${history.size}")
            val delta = HistoryDelta.from(history)
            delta.removed.map { localId(account, it) }.chunked(SQL_CHUNK).forEach { messageDao.delete(it) }
            val stored = SyncTiming.measure("gmail fetch", { n -> "messages=$n" }) { fetchAndStore(account, auth, delta.changed.toList()) }
            accountDao.updateCursor(account.id.value, latest, System.currentTimeMillis())
            SyncResult(changed = stored, removed = delta.removed.size, cursor = latest)
        }
    }

    private suspend fun fullResync(account: Account, window: Duration, clearFirst: Boolean): SyncResult {
        if (clearFirst) messageDao.deleteAllForAccount(account.id.value)
        initialSync(account, window)
        return SyncResult(changed = 0, removed = 0, cursor = null, fullResync = true)
    }

    override suspend fun listFolders(account: Account): List<RemoteFolder> = withAuth(account) { auth ->
        api.labels(auth).labels.orEmpty()
            .filter { it.type == "user" }
            .map { RemoteFolder(labelId = it.id, name = it.name, isLabel = true) }
    }

    override suspend fun createFolder(account: Account, name: String): RemoteFolder = withAuth(account) { auth ->
        val made = labelCall(name) { api.createLabel(auth, NewLabel(name.trim())) }
        RemoteFolder(made.id, made.name, isLabel = true)
    }

    override suspend fun renameFolder(account: Account, labelId: String, name: String): RemoteFolder = withAuth(account) { auth ->
        val renamed = labelCall(name) { api.renameLabel(auth, labelId, NewLabel(name.trim())) }
        RemoteFolder(renamed.id, renamed.name, isLabel = true)
    }

    override suspend fun deleteFolder(account: Account, labelId: String) = withAuth(account) { auth ->
        permanentOn4xx { ignore404 { api.deleteLabel(auth, labelId) } }
    }

    /** Gmail answers 409 when a label with that name exists. */
    private inline fun <T> labelCall(name: String, block: () -> T): T = try {
        block()
    } catch (e: HttpException) {
        if (e.code() == HTTP_CONFLICT) throw FolderExistsException(name)
        if (e.code() == HTTP_BAD_REQUEST) throw PermanentFailureException("Gmail refused the label name", e)
        throw e
    }

    /** Recent mail with one label, including Spam (which normal listing leaves out). ARCHIVE means "not in Inbox". */
    override suspend fun syncLabel(account: Account, labelId: String, window: Duration) = withAuth(account) { auth ->
        val days = "newer_than:${window.toDays()}d"
        val resp = when (labelId) {
            SystemLabels.ARCHIVE -> api.listMessages(auth, query = "-in:inbox -in:sent -in:spam -in:trash $days", maxResults = LABEL_FETCH)
            SystemLabels.SPAM -> api.listMessages(auth, query = days, maxResults = LABEL_FETCH, labelIds = labelId, includeSpamTrash = true)
            else -> api.listMessages(auth, query = days, maxResults = LABEL_FETCH, labelIds = labelId)
        }
        fetchAndStore(account, auth, resp.messages.orEmpty().map { it.id })
        Unit
    }

    override suspend fun sendAsAliases(account: Account): List<EmailAddress> = withAuth(account) { auth ->
        api.sendAs(auth).sendAs.orEmpty()
            .filter { it.isPrimary != true && it.verificationStatus.let { s -> s == null || s == "accepted" } }
            .filter { !it.sendAsEmail.equals(account.email, ignoreCase = true) }
            .map { EmailAddress(it.sendAsEmail, it.displayName?.takeIf { n -> n.isNotBlank() }) }
    }

    override suspend fun autoReply(account: Account): AutoReply = withAuth(account) { auth ->
        val v = api.vacation(auth)
        val ends = v.endTime?.toLongOrNull()
        AutoReply(
            // Gmail keeps "enabled" after the end date; it simply stops replying. Show it as off then.
            enabled = v.enableAutoReply && (ends == null || ends > System.currentTimeMillis()),
            subject = v.responseSubject.orEmpty(),
            message = v.responseBodyPlainText.orEmpty(),
            endsAtMillis = ends,
        )
    }

    /**
     * One filter per blocked sender: "from this address, send to Trash" (Gmail's own "Delete it"). The IDs of the
     * ones made here are noted, and only those are ever removed: you may have made one just like it yourself.
     */
    override suspend fun setServerBlocked(account: Account, addresses: Set<String>) {
        val auth = "Bearer " + authorizer.accessTokenWith(account, listOf(GmailAuthorizer.SCOPE_SETTINGS))
        try {
            val ours = api.filters(auth).filter.orEmpty().filter(::isBlockFilter)
            val have = ours.mapNotNull { f -> f.criteria?.from?.lowercase()?.let { it to f } }.toMap()
            // Older versions kept no note: the first time, the filters for senders blocked now are taken to be ours.
            val made = (madeFilters(account) ?: have.filterKeys { it in addresses }.values.mapNotNull { it.id }.toSet()).toMutableSet()
            noteFilters(account, made)
            for (filter in ours) {
                val id = filter.id?.takeIf { it in made && filter.criteria?.from?.lowercase() !in addresses } ?: continue
                ignore404 { api.deleteFilter(auth, id) }
                made -= id
            }
            for (address in addresses - have.keys) {
                val filter =
                    GmailFilter(criteria = FilterCriteria(from = address), action = FilterAction(addLabelIds = listOf(TRASH)))
                api.createFilter(auth, filter).id?.let { made += it }
                noteFilters(account, made)
            }
            noteFilters(account, made)
        } catch (e: HttpException) {
            if (e.code() == 401) throw ReauthRequiredException(account.id, e)
            throw e
        }
    }

    private fun madeFilters(account: Account): Set<String>? = filterNotes.getStringSet(account.id.value, null)

    private fun noteFilters(account: Account, ids: Set<String>) = filterNotes.edit().putStringSet(account.id.value, ids.toSet()).apply()

    override suspend fun setAutoReply(account: Account, reply: AutoReply) {
        val token = authorizer.accessTokenWith(account, listOf(GmailAuthorizer.SCOPE_SETTINGS))
        try {
            api.setVacation(
                "Bearer $token",
                GmailVacation(
                    enableAutoReply = reply.enabled,
                    responseSubject = reply.subject.ifBlank { null },
                    responseBodyPlainText = reply.message,
                    restrictToContacts = false,
                    restrictToDomain = false,
                    startTime = if (reply.enabled) System.currentTimeMillis().toString() else null,
                    endTime = reply.endsAtMillis?.toString(),
                ),
            )
        } catch (e: HttpException) {
            if (e.code() == 401) throw ReauthRequiredException(account.id, e)
            throw e
        }
    }

    private fun isGmailLabel(label: String) = label != SystemLabels.ARCHIVE && !label.startsWith(SystemLabels.FOLDER_PREFIX)

    override suspend fun fetchBody(account: Account, messageId: MessageId) = withAuth(account) { auth ->
        val local = messageDao.get(messageId.value) ?: return@withAuth
        val msg = try {
            api.getMessage(auth, local.remoteId, GmailApi.FORMAT_FULL)
        } catch (e: HttpException) {
            if (e.code() == 404) {
                messageDao.delete(listOf(local.id))
                return@withAuth
            }
            throw e
        }
        val parsed = msg.payload?.let(GmailMimeParser::parse) ?: ParsedBody(null, null, emptyList())
        // An invitation sent only as an .ics file has to be fetched; it's a few kilobytes.
        val calendar = parsed.calendar ?: parsed.calendarAttachmentId?.let { id ->
            runCatching { api.getAttachment(auth, local.remoteId, id).data?.let(GmailMimeParser::decodeBase64Url)?.toString(Charsets.UTF_8) }.getOrNull()
        }
        messageDao.saveBody(
            MessageBodyEntity(local.id, parsed.html, parsed.plainText, calendar = calendar, fetchedAtMillis = System.currentTimeMillis()),
            parsed.attachments.map {
                AttachmentEntity(
                    id = "${local.id}|${it.partId}",
                    messageId = local.id,
                    remoteId = it.attachmentId,
                    filename = it.filename,
                    mimeType = it.mimeType,
                    sizeBytes = it.size,
                    isInline = it.isInline,
                    contentId = it.contentId,
                )
            },
        )
    }

    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray =
        withAuth(account) { auth ->
            val message = checkNotNull(messageDao.get(attachment.messageId.value)) { "message gone" }
            val row = checkNotNull(messageDao.attachment(attachment.id)) { "attachment gone" }
            val body = api.getAttachment(auth, message.remoteId, row.remoteId)
            GmailMimeParser.decodeBase64Url(checkNotNull(body.data) { "empty attachment" })
        }

    override suspend fun apply(account: Account, op: PendingOp) = withAuth(account) { auth ->
        val remoteIds = messageDao.getMany(op.messageIds.map { it.value }).map { it.remoteId }
        if (remoteIds.isEmpty()) return@withAuth // messages deleted locally since; nothing to do
        permanentOn4xx {
            when (op) {
                is PendingOp.Modify -> {
                    // Gmail has no Archive label (archived = not in INBOX) and no folders; those are other providers'.
                    val add = op.addLabels.filter(::isGmailLabel)
                    val remove = op.removeLabels.filter(::isGmailLabel)
                    if (add.isNotEmpty() || remove.isNotEmpty()) {
                        remoteIds.chunked(BATCH_MODIFY_LIMIT).forEach { ids -> api.batchModify(auth, BatchModifyRequest(ids, add, remove)) }
                    }
                }
                is PendingOp.Trash -> remoteIds.forEach { ignore404 { api.trash(auth, it) } }
                is PendingOp.Untrash -> remoteIds.forEach { ignore404 { api.untrash(auth, it) } }
            }
        }
    }

    override suspend fun send(account: Account, message: OutgoingMessage) = withAuth(account) { auth ->
        val raw = Base64.getUrlEncoder().withoutPadding().encodeToString(MimeBuilder.build(message))
        permanentOn4xx { api.send(auth, SendRequest(raw, message.threadRemoteId)) }
        Unit
    }

    override suspend fun saveDraft(account: Account, message: OutgoingMessage, replaces: String?): RemoteDraft = withAuth(account) { auth ->
        val raw = Base64.getUrlEncoder().withoutPadding().encodeToString(MimeBuilder.build(message))
        val body = DraftRequest(SendRequest(raw, message.threadRemoteId))
        val updated = replaces?.let { id ->
            try {
                api.updateDraft(auth, id, body)
            } catch (e: HttpException) {
                // Sent or discarded elsewhere meanwhile: save it as a new draft instead.
                if (e.code() != HTTP_NOT_FOUND) throw e
                null
            }
        }
        val draft = updated ?: api.createDraft(auth, body)
        RemoteDraft(draft.id, draft.message?.id.orEmpty())
    }

    override suspend fun deleteDraft(account: Account, remoteId: String) = withAuth(account) { auth ->
        ignore404 { api.deleteDraft(auth, remoteId) }
    }

    override suspend fun listDrafts(account: Account): List<RemoteDraft> = withAuth(account) { auth ->
        api.listDrafts(auth).drafts.orEmpty().map { RemoteDraft(it.id, it.message?.id.orEmpty()) }
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = withAuth(account) { auth ->
        val local = messageDao.get(messageId.value) ?: return@withAuth null
        try {
            api.getMessage(auth, local.remoteId, GmailApi.FORMAT_RAW).raw?.let { Base64.getUrlDecoder().decode(it) }
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
            null
        }
    }

    override suspend fun fetchDraft(account: Account, remoteId: String): ByteArray? = withAuth(account) { auth ->
        try {
            api.getDraft(auth, remoteId).message?.raw?.let { Base64.getUrlDecoder().decode(it) }
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
            null
        }
    }

    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = withAuth(account) { auth ->
        val q = gmailSearchQuery(query, filters)
        val ids = api.listMessages(auth, query = q, maxResults = SEARCH_LIMIT).messages.orEmpty().map { it.id }
        fetchAndStore(account, auth, ids)
        ids.map { MessageId(localId(account, it)) }
    }

    /** 4xx other than 401 (handled by withAuth) and 429 (rate limit) won't succeed on retry. */
    private inline fun <T> permanentOn4xx(block: () -> T): T = try {
        block()
    } catch (e: HttpException) {
        val code = e.code()
        if (code in 400..499 && code != 401 && code != 429) throw PermanentFailureException("Gmail rejected request: $code", e)
        throw e
    }

    private inline fun ignore404(block: () -> Unit) {
        try {
            block()
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
        }
    }

    /**
     * Fetches metadata for [remoteIds] and stores it, newest first as listed. Returns how many were stored.
     * Goes [BATCH_SIZE] at a time through Gmail's batch endpoint, paced to stay under Google's per-user limit;
     * lookups Google turns away for speed are asked for again after a pause. If a batch call itself fails, that
     * part falls back to one request per message.
     */
    private suspend fun fetchAndStore(account: Account, auth: String, remoteIds: List<String>): Int {
        if (remoteIds.isEmpty()) return 0
        val pace = BatchPace()
        var round = 0
        var (stored, again) = batchRound(account, auth, remoteIds, pace)
        while (again.isNotEmpty() && round < MAX_BATCH_ROUNDS) {
            delay(BATCH_BACKOFF_MS shl round)
            round++
            val (more, left) = batchRound(account, auth, again, pace)
            stored += more
            again = left
        }
        if (again.isNotEmpty()) {
            // Still unanswered after the pauses: the slow way, which has its own pacing and retries.
            SyncTiming.note("gmail batch: ${again.size} unanswered; one by one")
            stored += fetchOneByOne(account, auth, again)
        }
        return stored
    }

    /** Keeps batch calls under Google's per-user limit: each lookup counts, so the gap grows with the batch. */
    private class BatchPace {
        private var last = 0L

        suspend fun before(lookups: Int) {
            val wait = last + lookups * MS_PER_LOOKUP - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            last = System.currentTimeMillis()
        }
    }

    /** One pass over [ids] in batches: how many were stored, and which to ask for again. */
    private suspend fun batchRound(account: Account, auth: String, ids: List<String>, pace: BatchPace): Pair<Int, List<String>> {
        var stored = 0
        val again = mutableListOf<String>()
        for (chunk in ids.chunked(BATCH_SIZE)) {
            pace.before(chunk.size)
            val result = try {
                batch.metadata(auth, chunk, METADATA_HEADERS)
            } catch (e: GmailUnauthorizedException) {
                throw ReauthRequiredException(account.id, e)
            } catch (e: java.io.IOException) {
                MailLog.w(TAG, "batch failed; fetching one by one", e)
                SyncTiming.note("gmail batch failed (${e.javaClass.simpleName}); one by one for ${chunk.size}")
                null
            }
            if (result == null) {
                stored += fetchOneByOne(account, auth, chunk)
            } else {
                stored += store(account, result.messages, result.gone)
                again += result.retry
            }
        }
        return stored to again
    }

    /** The slow way, one request per message: only when a batch call fails outright. */
    private suspend fun fetchOneByOne(account: Account, auth: String, remoteIds: List<String>): Int {
        val permits = Semaphore(PARALLEL_REQUESTS)
        val messages = coroutineScope {
            remoteIds.map { id ->
                async {
                    permits.withPermit {
                        try {
                            api.getMessage(auth, id, GmailApi.FORMAT_METADATA, METADATA_HEADERS)
                        } catch (e: HttpException) {
                            if (e.code() == 404) null else throw e // deleted since it was listed
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return store(account, messages, remoteIds.toSet() - messages.map { it.id }.toSet())
    }

    private suspend fun store(account: Account, fetched: List<GmailMessage>, gone: Set<String>): Int {
        if (gone.isNotEmpty()) messageDao.delete(gone.map { localId(account, it) })
        // Drafts live in the Drafts list (see listDrafts), never among a conversation's messages.
        val messages = fetched.filterNot { DRAFT_LABEL in it.labelIds.orEmpty() }
        // Messages with unconfirmed local edits keep their local state until the edit is applied.
        val pending = pendingOpDao.pendingMessageIds(account.id.value).toSet()
        val fresh = messages.filter { localId(account, it.id) !in pending }
        val rows = fresh.map { it.toEntity(account) }
        val labels = fresh.flatMap { m -> m.labelIds.orEmpty().map { MessageLabelEntity(localId(account, m.id), it) } }
        messageDao.upsertWithLabels(rows, labels)
        return rows.size
    }

    private fun GmailMessage.toEntity(account: Account): MessageEntity {
        val headers = payload
        val from = EmailAddress.parseList(headers?.header("From")).firstOrNull()
        val labels = labelIds.orEmpty()
        return MessageEntity(
            id = localId(account, id),
            accountId = account.id.value,
            threadId = "${account.id.value}|$threadId",
            remoteId = id,
            fromAddress = from?.address.orEmpty(),
            fromName = from?.name,
            toLine = headers?.header("To").orEmpty(),
            ccLine = headers?.header("Cc").orEmpty(),
            replyToLine = headers?.header("Reply-To").orEmpty(),
            messageIdHeader = headers?.header("Message-ID") ?: headers?.header("Message-Id"),
            referencesHeader = headers?.header("References"),
            listUnsubscribe = headers?.header("List-Unsubscribe"),
            listUnsubscribePost = headers?.header("List-Unsubscribe-Post"),
            // Gmail lists its own Authentication-Results first.
            authResults = headers?.header("Authentication-Results"),
            autocrypt = headers?.header("Autocrypt"),
            readReceiptRequested = headers?.header("Disposition-Notification-To") != null || headers?.header("Return-Receipt-To") != null,
            subject = headers?.header("Subject").orEmpty(),
            snippet = Parser.unescapeEntities(snippet.orEmpty(), false),
            receivedAtMillis = internalDate?.toLongOrNull() ?: 0L,
            isRead = SystemLabels.UNREAD !in labels,
            isStarred = SystemLabels.STARRED in labels,
            // Metadata format has no part list; multipart/mixed is the standard container for attachments.
            hasAttachments = payload?.mimeType.equals("multipart/mixed", ignoreCase = true),
        )
    }

    /** Runs [block] with a fresh `Bearer` header; a 401 from Gmail means the grant is gone. */
    private suspend inline fun <T> withAuth(account: Account, block: (String) -> T): T {
        val token = SyncTiming.measure("gmail token") { authorizer.accessToken(account) }
        return try {
            block("Bearer $token")
        } catch (e: HttpException) {
            if (e.code() == 401) throw ReauthRequiredException(account.id, e)
            throw e
        }
    }

    internal companion object {
        const val TAG = "GmailEngine"
        const val MAX_INITIAL_MESSAGES = 2_000
        const val LABEL_FETCH = 200
        const val PARALLEL_REQUESTS = 8

        /** Lookups per batch call; Google suggests no more than 50. */
        const val BATCH_SIZE = 40

        /** Google allows about 50 lookups a second per user; this keeps to 40. */
        const val MS_PER_LOOKUP = 25L
        const val MAX_BATCH_ROUNDS = 3
        const val BATCH_BACKOFF_MS = 2_000L
        const val SQL_CHUNK = 200
        val METADATA_HEADERS = listOf(
            "From", "To", "Cc", "Reply-To", "Subject", "Date", "Message-ID", "References",
            "List-Unsubscribe", "List-Unsubscribe-Post",
            "Authentication-Results", "Disposition-Notification-To", "Return-Receipt-To", "Autocrypt",
        )
        const val BATCH_MODIFY_LIMIT = 1000
        const val SEARCH_LIMIT = 50
        const val HTTP_NOT_FOUND = 404
        const val HTTP_CONFLICT = 409
        const val TRASH = "TRASH"

        /** A filter this app made to block a sender: only a sender to match, only Trash to add. */
        fun isBlockFilter(f: GmailFilter): Boolean {
            val c = f.criteria ?: return false
            val onlyFrom = !c.from.isNullOrBlank() && c.to == null && c.subject == null && c.query == null && c.negatedQuery == null &&
                c.hasAttachment == null
            return onlyFrom && f.action?.addLabelIds == listOf(TRASH) && f.action.removeLabelIds.isNullOrEmpty() && f.action.forward == null
        }
        const val HTTP_BAD_REQUEST = 400
        const val DRAFT_LABEL = "DRAFT"

        fun localId(account: Account, remoteId: String) = "${account.id.value}|$remoteId"
    }
}
