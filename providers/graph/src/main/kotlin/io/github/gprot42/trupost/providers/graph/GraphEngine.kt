package io.github.gprot42.trupost.providers.graph

import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.FolderStateDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.sync.FolderEditing
import io.github.gprot42.trupost.core.sync.FolderExistsException
import io.github.gprot42.trupost.core.sync.FolderNotEmptyException
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.ServerBlocking
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.RemoteDraft
import io.github.gprot42.trupost.core.sync.RemoteFolder
import io.github.gprot42.trupost.core.sync.ServerDrafts
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.SyncResult
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import io.github.gprot42.trupost.core.common.NetworkRoute

/**
 * Microsoft 365 / Outlook.com via Graph. Inbox, Sent and Deleted Items are synced with delta queries;
 * archive and trash are moves (immutable IDs keep a message's ID stable across moves).
 */
@Singleton
class GraphEngine @Inject constructor(
    private val api: GraphApi,
    private val auth: MicrosoftAuth,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val folderStateDao: FolderStateDao,
) : MailEngine, ServerDrafts, FolderEditing, ServerBlocking {

    override val provider = Provider.MICROSOFT

    override suspend fun initialSync(account: Account, window: Duration) {
        sync(account, window)
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult = sync(account, window)

    override suspend fun signOut(account: Account) = auth.forget(account.id.value)

    override suspend fun listFolders(account: Account): List<RemoteFolder> = withAuth(account) { bearer ->
        val system = folderIds(account, bearer).keys + SKIPPED_FOLDERS.mapNotNull { name ->
            runCatching { api.folder(bearer, name).id }.getOrNull()
        }
        api.folders(bearer).value
            .filter { it.id !in system && it.isHidden != true && !it.displayName.isNullOrBlank() }
            .map { RemoteFolder(SystemLabels.FOLDER_PREFIX + it.id, it.displayName.orEmpty(), isLabel = false) }
    }

    override suspend fun createFolder(account: Account, name: String): RemoteFolder = withAuth(account) { bearer ->
        val made = folderCall(name) { api.createFolder(bearer, GraphFolderName(name.trim())) }
        RemoteFolder(SystemLabels.FOLDER_PREFIX + made.id, made.displayName ?: name.trim(), isLabel = false)
    }

    override suspend fun renameFolder(account: Account, labelId: String, name: String): RemoteFolder = withAuth(account) { bearer ->
        val id = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val renamed = folderCall(name) { api.renameFolder(bearer, id, GraphFolderName(name.trim())) }
        RemoteFolder(labelId, renamed.displayName ?: name.trim(), isLabel = false)
    }

    override suspend fun deleteFolder(account: Account, labelId: String) = withAuth(account) { bearer ->
        val id = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val folder = try {
            api.folder(bearer, id)
        } catch (e: HttpException) {
            if (e.code() == HTTP_NOT_FOUND) return@withAuth
            throw e
        }
        if ((folder.totalItemCount ?: 0) > 0 || (folder.childFolderCount ?: 0) > 0) throw FolderNotEmptyException()
        try {
            api.deleteFolder(bearer, id)
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
        }
    }

    /** Outlook answers 409 (ErrorFolderExists) for a name already in use, and 400 for one it won't take. */
    private inline fun <T> folderCall(name: String, block: () -> T): T = try {
        block()
    } catch (e: HttpException) {
        if (e.code() == HTTP_CONFLICT) throw FolderExistsException(name)
        if (e.code() == HTTP_BAD_REQUEST) throw PermanentFailureException("Outlook refused the folder name", e)
        throw e
    }

    override suspend fun syncLabel(account: Account, labelId: String, window: Duration) = withAuth(account) { bearer ->
        val folderIds = folderIds(account, bearer)
        val folder = when {
            labelId.startsWith(SystemLabels.FOLDER_PREFIX) -> labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
            else -> FOLDERS.firstOrNull { it.second == labelId }?.first?.takeIf { labelId in folderIds.values }
        } ?: return@withAuth
        syncFolder(account, bearer, folder, labelId, window, folderIds)
        Unit
    }

    override suspend fun autoReply(account: Account): AutoReply = withAuth(account) { bearer ->
        val r = needsNewConsent(account) { api.autoReplies(bearer) }
        val ends = r.scheduledEndDateTime?.let(::parseUtc)
        AutoReply(
            enabled = r.status == "alwaysEnabled" || (r.status == "scheduled" && (ends == null || ends > System.currentTimeMillis())),
            subject = "",
            message = r.externalReplyMessage?.let(::htmlToText) ?: r.internalReplyMessage?.let(::htmlToText).orEmpty(),
            endsAtMillis = if (r.status == "scheduled") ends else null,
        )
    }

    /**
     * One inbox rule per blocked sender, "from this address: delete" (to Deleted Items), named so the app can tell
     * its own rules from yours: only those are ever changed.
     */
    override suspend fun setServerBlocked(account: Account, addresses: Set<String>) = withAuth(account) { bearer ->
        val ours = needsNewConsent(account) { api.messageRules(bearer) }.value.filter { it.displayName.startsWith(BLOCK_RULE_PREFIX) }
        val have = ours.associateBy { it.displayName.removePrefix(BLOCK_RULE_PREFIX).lowercase() }
        for ((address, rule) in have) {
            if (address !in addresses) rule.id?.let { id -> ignoreNotFound { api.deleteMessageRule(bearer, id) } }
        }
        for (address in addresses - have.keys) {
            api.createMessageRule(
                bearer,
                GraphRule(
                    displayName = BLOCK_RULE_PREFIX + address,
                    sequence = 1,
                    isEnabled = true,
                    conditions = RuleConditions(fromAddresses = listOf(Recipient(EmailAddressDto(address = address)))),
                    actions = RuleActions(delete = true, stopProcessingRules = true),
                ),
            )
        }
    }

    private suspend fun ignoreNotFound(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
        }
    }

    override suspend fun setAutoReply(account: Account, reply: AutoReply) = withAuth(account) { bearer ->
        // Outlook stores HTML; keep line breaks.
        val html = reply.message.split("\n").joinToString("<br>", transform = ::escapeHtml)
        val now = java.time.Instant.now()
        val ends = reply.endsAtMillis
        val setting = when {
            !reply.enabled -> GraphAutoReplies(status = "disabled")
            ends != null -> GraphAutoReplies(
                status = "scheduled", externalAudience = "all", internalReplyMessage = html, externalReplyMessage = html,
                scheduledStartDateTime = GraphDateTime(utc(now.toEpochMilli()), "UTC"),
                scheduledEndDateTime = GraphDateTime(utc(ends), "UTC"),
            )
            else -> GraphAutoReplies(status = "alwaysEnabled", externalAudience = "all", internalReplyMessage = html, externalReplyMessage = html)
        }
        needsNewConsent(account) { api.setMailboxSettings(bearer, GraphMailboxSettings(setting)) }
    }

    /** Accounts added before this permission existed get 403: they need to sign in again once. */
    private suspend fun <T> needsNewConsent(account: Account, call: suspend () -> T): T = try {
        call()
    } catch (e: HttpException) {
        if (e.code() == 403) throw ReauthRequiredException(account.id, e)
        throw e
    }

    private fun utc(millis: Long) = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME
        .format(java.time.LocalDateTime.ofEpochSecond(millis / 1000, 0, java.time.ZoneOffset.UTC))

    private fun parseUtc(t: GraphDateTime): Long? = runCatching {
        java.time.LocalDateTime.parse(t.dateTime.substringBefore('.')).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
    }.getOrNull()

    /** Outlook keeps the reply as HTML; we edit it as plain text with line breaks. */
    private fun htmlToText(html: String) = html
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
        .replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .lines().joinToString("\n") { it.trimEnd() }.trim()

    private fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** An invitation sent as an .ics file. (Outlook's own meeting requests carry no file; those aren't read yet.) */
    private suspend fun inviteText(bearer: String, remoteId: String, attachments: List<GraphAttachment>): String? {
        val ics = attachments.firstOrNull {
            it.contentType?.startsWith("text/calendar", true) == true || it.name?.endsWith(".ics", true) == true
        } ?: return null
        return runCatching { api.attachmentBytes(bearer, remoteId, ics.id).use { it.string() } }.getOrNull()
    }

    /** Where a label change moves a message, if anywhere. Leaving the inbox with nowhere else named means Archive. */
    private fun moveTarget(op: PendingOp.Modify): String? {
        val add = op.addLabels
        add.firstOrNull { it.startsWith(SystemLabels.FOLDER_PREFIX) }?.let { return it.removePrefix(SystemLabels.FOLDER_PREFIX) }
        return when {
            SystemLabels.SPAM in add -> "junkemail"
            SystemLabels.INBOX in add -> "inbox"
            SystemLabels.ARCHIVE in add || SystemLabels.INBOX in op.removeLabels -> "archive"
            else -> null
        }
    }

    private suspend fun sync(account: Account, window: Duration): SyncResult = withAuth(account) { bearer ->
        var changed = 0
        var removed = 0
        val folderIds = folderIds(account, bearer)
        // Some mailboxes have no Archive folder; skip what this one doesn't have rather than failing the sync.
        for ((wellKnown, label) in FOLDERS.filter { (_, label) -> label in folderIds.values }) {
            val (c, r) = syncFolder(account, bearer, wellKnown, label, window, folderIds)
            changed += c
            removed += r
        }
        SyncResult(changed, removed, cursor = null)
    }

    private suspend fun syncFolder(
        account: Account, bearer: String, wellKnown: String, label: String, window: Duration, folderIds: Map<String, String>,
    ): Pair<Int, Int> {
        val acct = account.id.value
        val state = folderStateDao.get(acct, wellKnown)
        var url = state?.deltaLink ?: initialDeltaUrl(wellKnown, window)
        var changed = 0
        var removed = 0
        while (true) {
            val page = try {
                api.delta(bearer, url)
            } catch (e: HttpException) {
                // 410: the delta token expired. Start this folder over.
                if (e.code() == 410 && state?.deltaLink != null) {
                    folderStateDao.upsert(FolderStateEntity(acct, wellKnown))
                    return syncFolder(account, bearer, wellKnown, label, window, folderIds)
                }
                throw e
            }
            val pending = pendingOpDao.pendingMessageIds(acct).toSet()
            val (gone, present) = page.value.partition { it.removed != null }
            // "Removed" means from this folder. A message moved to a folder already checked is stored there by now.
            val goneIds = gone.map { localId(acct, it.id) }.filter { it !in pending }
                .chunked(SQL_CHUNK).flatMap { messageDao.idsWithLabel(it, label) }
            goneIds.chunked(SQL_CHUNK).forEach { messageDao.delete(it) }
            removed += goneIds.size
            changed += store(acct, present.filter { localId(acct, it.id) !in pending }, folderIds, fallbackLabel = label)
            when {
                page.nextLink != null -> url = page.nextLink
                page.deltaLink != null -> {
                    folderStateDao.upsert(FolderStateEntity(acct, wellKnown, deltaLink = page.deltaLink))
                    break
                }
                else -> break
            }
        }
        return changed to removed
    }

    /** Graph's own folder IDs for inbox/sent/deleted, so search results get the right label. Cached per account. */
    private suspend fun folderIds(account: Account, bearer: String): Map<String, String> {
        val acct = account.id.value
        return FOLDERS.mapNotNull { (wellKnown, label) ->
            val key = "id:$wellKnown"
            val id = folderStateDao.get(acct, key)?.deltaLink ?: try {
                api.folder(bearer, wellKnown).id.also { folderStateDao.upsert(FolderStateEntity(acct, key, deltaLink = it)) }
            } catch (e: HttpException) {
                if (e.code() == 404) null else throw e
            }
            id?.let { it to label }
        }.toMap()
    }

    private suspend fun store(acct: String, messages: List<GraphMessage>, folderIds: Map<String, String>, fallbackLabel: String?): Int {
        if (messages.isEmpty()) return 0
        // What only comes with the whole message (unsubscribe links, sign-in results) is kept from last time.
        val existing = messages.map { localId(acct, it.id) }.chunked(SQL_CHUNK).flatMap { messageDao.getMany(it) }.associateBy { it.id }
        val rows = messages.map { m ->
            val row = toEntity(acct, m)
            val old = existing[row.id] ?: return@map row
            row.copy(
                referencesHeader = old.referencesHeader,
                listUnsubscribe = old.listUnsubscribe,
                listUnsubscribePost = old.listUnsubscribePost,
                authResults = old.authResults,
                autocrypt = old.autocrypt,
            )
        }
        val labels = messages.flatMap { m ->
            val id = localId(acct, m.id)
            listOfNotNull(
                (folderIds[m.parentFolderId] ?: fallbackLabel ?: m.parentFolderId?.let { SystemLabels.FOLDER_PREFIX + it })?.let { MessageLabelEntity(id, it) },
                if (m.isRead == false) MessageLabelEntity(id, SystemLabels.UNREAD) else null,
                if (m.flag?.flagStatus == "flagged") MessageLabelEntity(id, SystemLabels.STARRED) else null,
            )
        }
        messageDao.upsertWithLabels(rows, labels)
        return rows.size
    }

    override suspend fun fetchBody(account: Account, messageId: MessageId) = withAuth(account) { bearer ->
        val row = messageDao.get(messageId.value) ?: return@withAuth
        val message = try {
            // internetMessageHeaders is only available per message, so unsubscribe info arrives with the body.
            api.message(bearer, row.remoteId, "body,hasAttachments,internetMessageHeaders")
        } catch (e: HttpException) {
            if (e.code() == 404) {
                messageDao.delete(listOf(row.id))
                return@withAuth
            }
            throw e
        }
        val headers = message.internetMessageHeaders.orEmpty()
        fun header(name: String) = headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
        header("List-Unsubscribe")?.let { messageDao.setUnsubscribe(row.id, it, header("List-Unsubscribe-Post")) }
        header("Authentication-Results")?.let { messageDao.setAuthResults(row.id, it) }
        // The sender's OpenPGP key, if their mail app sends one. More than one header means "ignore them all".
        headers.filter { it.name.equals("Autocrypt", ignoreCase = true) }.singleOrNull()?.value?.let { messageDao.setAutocrypt(row.id, it) }
        val content = message.body?.content
        val isHtml = message.body?.contentType.equals("html", ignoreCase = true)
        val attachments = if (message.hasAttachments == true || row.hasAttachments) api.attachments(bearer, row.remoteId).value else emptyList()
        val calendar = inviteText(bearer, row.remoteId, attachments)
        messageDao.saveBody(
            MessageBodyEntity(
                row.id, if (isHtml) content else null, if (isHtml) null else content,
                fetchedAtMillis = System.currentTimeMillis(), calendar = calendar,
            ),
            attachments.map {
                AttachmentEntity(
                    id = "${row.id}|${it.id}", messageId = row.id, remoteId = it.id, filename = it.name ?: "attachment",
                    mimeType = it.contentType ?: "application/octet-stream", sizeBytes = it.size, isInline = it.isInline, contentId = null,
                )
            },
        )
    }

    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray = withAuth(account) { bearer ->
        val row = checkNotNull(messageDao.get(attachment.messageId.value)) { "message gone" }
        val stored = checkNotNull(messageDao.attachment(attachment.id)) { "attachment gone" }
        api.attachmentBytes(bearer, row.remoteId, stored.remoteId).use { it.bytes() }
    }

    override suspend fun apply(account: Account, op: PendingOp) = withAuth(account) { bearer ->
        val rows = messageDao.getMany(op.messageIds.map { it.value })
        for (row in rows) {
            permanentOn4xx {
                when (op) {
                    is PendingOp.Modify -> {
                        if (SystemLabels.UNREAD in op.addLabels) api.update(bearer, row.remoteId, buildJsonObject { put("isRead", false) })
                        if (SystemLabels.UNREAD in op.removeLabels) api.update(bearer, row.remoteId, buildJsonObject { put("isRead", true) })
                        if (SystemLabels.STARRED in op.addLabels) api.update(bearer, row.remoteId, flag("flagged"))
                        if (SystemLabels.STARRED in op.removeLabels) api.update(bearer, row.remoteId, flag("notFlagged"))
                        moveTarget(op)?.let { api.move(bearer, row.remoteId, MoveRequest(it)) }
                    }
                    is PendingOp.Trash -> api.move(bearer, row.remoteId, MoveRequest("deleteditems"))
                    is PendingOp.Untrash -> api.move(bearer, row.remoteId, MoveRequest(placeOutOfTrash(row.id)))
                }
            }
        }
    }

    /** The folder a message goes back to: where it was before it was deleted, if that is still known here. */
    private suspend fun placeOutOfTrash(messageId: String): String {
        val place = SystemLabels.placeOutOfTrash(messageDao.labelsOf(listOf(messageId)).map { it.labelId }.toSet())
        return FOLDERS.firstOrNull { (_, label) -> label == place }?.first ?: place.removePrefix(SystemLabels.FOLDER_PREFIX)
    }

    override suspend fun send(account: Account, message: OutgoingMessage) = withAuth(account) { bearer ->
        val mime = Base64.getEncoder().encodeToString(MimeBuilder.build(message))
        permanentOn4xx { api.sendMime(bearer, mime.toRequestBody("text/plain".toMediaType())) }
    }

    override suspend fun saveDraft(account: Account, message: OutgoingMessage, replaces: String?): RemoteDraft = withAuth(account) { bearer ->
        val mime = Base64.getEncoder().encodeToString(MimeBuilder.build(message))
        val draft = api.createDraftMime(bearer, mime.toRequestBody("text/plain".toMediaType()))
        // A draft can't be replaced in place from MIME: the new one is saved first, then the old one removed.
        replaces?.let { old -> runCatching { deleteIfThere(bearer, old) } }
        RemoteDraft(draft.id, draft.changeKey.orEmpty())
    }

    override suspend fun deleteDraft(account: Account, remoteId: String) = withAuth(account) { bearer -> deleteIfThere(bearer, remoteId) }

    override suspend fun listDrafts(account: Account): List<RemoteDraft> = withAuth(account) { bearer ->
        api.drafts(bearer).value.map { RemoteDraft(it.id, it.changeKey.orEmpty()) }
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = withAuth(account) { bearer ->
        val row = messageDao.get(messageId.value) ?: return@withAuth null
        try {
            api.mime(bearer, row.remoteId).use { it.bytes() }
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
            null
        }
    }

    override suspend fun fetchDraft(account: Account, remoteId: String): ByteArray? = withAuth(account) { bearer ->
        try {
            api.mime(bearer, remoteId).use { it.bytes() }
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
            null
        }
    }

    private suspend fun deleteIfThere(bearer: String, id: String) {
        try {
            api.delete(bearer, id)
        } catch (e: HttpException) {
            if (e.code() != HTTP_NOT_FOUND) throw e
        }
    }

    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = withAuth(account) { bearer ->
        val quoted = graphSearchQuery(query, filters) ?: return@withAuth emptyList()
        val page = api.search(bearer, quoted, GraphApi.SELECT, SEARCH_LIMIT)
        store(account.id.value, page.value, folderIds(account, bearer), fallbackLabel = null)
        page.value.map { MessageId(localId(account.id.value, it.id)) }
    }

    private fun toEntity(acct: String, m: GraphMessage) = MessageEntity(
        id = localId(acct, m.id),
        accountId = acct,
        threadId = "$acct|${m.conversationId ?: m.id}",
        remoteId = m.id,
        fromAddress = m.from?.emailAddress?.address.orEmpty(),
        fromName = m.from?.emailAddress?.name,
        toLine = m.toRecipients.format(),
        subject = m.subject.orEmpty(),
        snippet = m.bodyPreview.orEmpty().replace(Regex("""\s+"""), " ").trim(),
        receivedAtMillis = m.receivedDateTime?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
        isRead = m.isRead != false,
        isStarred = m.flag?.flagStatus == "flagged",
        hasAttachments = m.hasAttachments == true,
        ccLine = m.ccRecipients.format(),
        replyToLine = m.replyTo.format(),
        messageIdHeader = m.internetMessageId,
        readReceiptRequested = m.isReadReceiptRequested == true,
    )

    private fun List<Recipient>?.format() = orEmpty().mapNotNull { r ->
        val a = r.emailAddress?.address ?: return@mapNotNull null
        EmailAddress(a, r.emailAddress.name?.takeIf { it != a }).formatted()
    }.joinToString(", ")

    private fun flag(status: String) = buildJsonObject { putJsonObject("flag") { put("flagStatus", status) } }

    /** 404 = already gone (nothing to do); other 4xx except 401/429 won't succeed on retry. */
    private inline fun permanentOn4xx(block: () -> Unit) {
        try {
            block()
        } catch (e: HttpException) {
            val code = e.code()
            when {
                code == 404 -> Unit
                code in 400..499 && code != 401 && code != 429 -> throw PermanentFailureException("Graph rejected request: $code", e)
                else -> throw e
            }
        }
    }

    private suspend inline fun <T> withAuth(account: Account, block: (String) -> T): T {
        val bearer = "Bearer " + auth.accessToken(account)
        return try {
            block(bearer)
        } catch (e: HttpException) {
            if (e.code() == 401) throw ReauthRequiredException(account.id, e)
            throw e
        }
    }

    companion object {
        private const val SEARCH_LIMIT = 25
        private const val HTTP_NOT_FOUND = 404
        private const val SQL_CHUNK = 200

        /** The name of every inbox rule the app makes to block a sender; the address follows. */
        const val BLOCK_RULE_PREFIX = "Trupost: blocked "
        private const val HTTP_CONFLICT = 409
        private const val HTTP_BAD_REQUEST = 400
        /** Well-known Graph folder names and the labels they become. */
        val FOLDERS = listOf(
            "inbox" to SystemLabels.INBOX,
            "sentitems" to SystemLabels.SENT,
            "deleteditems" to SystemLabels.TRASH,
            "archive" to SystemLabels.ARCHIVE,
            "junkemail" to SystemLabels.SPAM,
        )

        /** Built-in folders that aren't for filing mail, left out of "Move to". */
        private val SKIPPED_FOLDERS = listOf("drafts", "outbox", "conversationhistory")

        fun localId(acct: String, remoteId: String) = "$acct|$remoteId"

        fun initialDeltaUrl(wellKnown: String, window: Duration, now: Instant = Instant.now()): String {
            val since = now.minus(window).truncatedTo(ChronoUnit.SECONDS).toString()
            val filter = URLEncoder.encode("receivedDateTime ge $since", "UTF-8").replace("+", "%20")
            return "${GraphApi.BASE_URL}me/mailFolders/$wellKnown/messages/delta?\$select=${GraphApi.SELECT}&\$filter=$filter"
        }
    }
}

/** Turns a completed Microsoft sign-in into a stored account. */
class GraphAccountSetup @Inject constructor(
    private val api: GraphApi,
    private val auth: MicrosoftAuth,
    private val accountDao: AccountDao,
) {
    suspend fun complete(state: net.openid.appauth.AuthState): AccountId {
        val me = api.me("Bearer " + auth.currentAccessToken(state))
        val email = (me.mail ?: me.userPrincipalName ?: error("no email address on account")).lowercase()
        val id = "microsoft:$email"
        accountDao.insertIfAbsent(AccountEntity(id, Provider.MICROSOFT, email, me.displayName))
        accountDao.setNeedsReauth(id, false)
        auth.save(id, state)
        return AccountId(id)
    }
}

@Module
@InstallIn(SingletonComponent::class)
object GraphNetworkModule {
    @Provides
    @Singleton
    fun provideGraphApi(): GraphApi = GraphApi.create(
        OkHttpClient.Builder()
            .proxySelector(NetworkRoute.proxySelector)
            // As for Gmail: a stalled connection is dropped and replaced quickly; large downloads still finish.
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build(),
    )
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class GraphEngineModule {
    @Binds
    @IntoSet
    abstract fun bindEngine(engine: GraphEngine): MailEngine
}
