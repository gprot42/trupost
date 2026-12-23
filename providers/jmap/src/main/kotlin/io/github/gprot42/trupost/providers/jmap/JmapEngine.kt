package io.github.gprot42.trupost.providers.jmap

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
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.FolderEditing
import io.github.gprot42.trupost.core.sync.FolderExistsException
import io.github.gprot42.trupost.core.sync.FolderNotEmptyException
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.ServerBlocking
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.RemoteDraft
import io.github.gprot42.trupost.core.sync.RemoteFolder
import io.github.gprot42.trupost.core.sync.ServerDrafts
import io.github.gprot42.trupost.core.sync.SyncResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * JMAP accounts (Fastmail, Stalwart and other JMAP servers).
 * - Mailboxes with a role become the system labels (inbox, sent, trash, junk, archive); others are folders.
 * - Keywords: \$seen and \$flagged are read and starred. Drafts (\$draft) stay out of the mailbox views.
 * - The first sync takes the window's mail; later ones ask only for what changed since the last state
 *   (Email/changes), and new mail is pushed over the server's event source while the app listens.
 */
@Singleton
class JmapEngine @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val folderStateDao: FolderStateDao,
    private val tokenStore: TokenStore,
) : MailEngine, ServerDrafts, FolderEditing, ServerBlocking {
    override val provider = Provider.JMAP

    /** How a client is made; tests point it at a server that advertises an address they can't reach directly. */
    internal var clientFor: (JmapConfig, String) -> JmapClient = { config, secret -> JmapClient(config, secret) }

    private class Mailboxes(val byRole: Map<String, String>, val names: Map<String, String>) {
        fun labelFor(id: String): String? = when (byRole.entries.firstOrNull { it.value == id }?.key) {
            "inbox" -> SystemLabels.INBOX
            "sent" -> SystemLabels.SENT
            "trash" -> SystemLabels.TRASH
            "junk" -> SystemLabels.SPAM
            "archive" -> SystemLabels.ARCHIVE
            "drafts" -> null
            else -> SystemLabels.FOLDER_PREFIX + id
        }

        fun idFor(label: String): String? = when (label) {
            SystemLabels.INBOX -> byRole["inbox"]
            SystemLabels.SENT -> byRole["sent"]
            SystemLabels.TRASH -> byRole["trash"]
            SystemLabels.SPAM -> byRole["junk"]
            SystemLabels.ARCHIVE -> byRole["archive"]
            else -> label.takeIf { it.startsWith(SystemLabels.FOLDER_PREFIX) }?.removePrefix(SystemLabels.FOLDER_PREFIX)
        }
    }

    override suspend fun initialSync(account: Account, window: Duration) {
        full(account, window)
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult = withClient(account) { c ->
        val state = folderStateDao.get(account.id.value, STATE_KEY)?.deltaLink ?: return@withClient full(account, window)
        try {
            changes(account, c, state)
        } catch (e: JmapMethodException) {
            if (e.type != "cannotCalculateChanges") throw e
            MailLog.i(TAG, "server can't say what changed; syncing the window again")
            full(account, window).copy(fullResync = true)
        }
    }

    /** The window's mail from scratch, and the state to ask for changes from next time. */
    private suspend fun full(account: Account, window: Duration): SyncResult = withClient(account) { c ->
        val since = Instant.now().minus(window)
        val r = c.call(
            "Email/query" to buildJsonObject {
                put("filter", buildJsonObject { put("after", since.toString()) })
                put("sort", buildJsonArray { add(buildJsonObject { put("property", "receivedAt"); put("isAscending", false) }) })
                put("limit", FULL_LIMIT)
            },
            "Email/get" to buildJsonObject {
                put("#ids", buildJsonObject { put("resultOf", "c0"); put("name", "Email/query"); put("path", "/ids") })
                put("properties", HEADER_PROPERTIES)
            },
        )
        val got = r.getValue("c1")
        val stored = store(account, c, got.array("list"))
        // Mail that left the window or the server since last time.
        val ids = got.array("list").mapNotNull { it.asObject()?.string("id") }.toSet()
        val gone = messageDao.remoteIdsWithPrefix(account.id.value, "").filter { it !in ids && !it.startsWith(LOCAL) }
        gone.chunked(SQL_CHUNK).forEach { messageDao.deleteByRemoteIds(account.id.value, it) }
        saveState(account, got.string("state"))
        SyncResult(changed = stored, removed = gone.size, cursor = null)
    }

    private suspend fun changes(account: Account, c: JmapClient, since: String): SyncResult {
        var state = since
        var changed = 0
        var removed = 0
        do {
            val r = c.call(
                "Email/changes" to buildJsonObject { put("sinceState", state); put("maxChanges", CHANGES_PAGE) },
                "Email/get" to buildJsonObject {
                    put("#ids", buildJsonObject { put("resultOf", "c0"); put("name", "Email/changes"); put("path", "/created") })
                    put("properties", HEADER_PROPERTIES)
                },
                "Email/get" to buildJsonObject {
                    put("#ids", buildJsonObject { put("resultOf", "c0"); put("name", "Email/changes"); put("path", "/updated") })
                    put("properties", HEADER_PROPERTIES)
                },
            )
            val ch = r.getValue("c0")
            changed += store(account, c, JsonArray(r.getValue("c1").array("list") + r.getValue("c2").array("list")))
            val destroyed = ch.array("destroyed").mapNotNull { (it as? JsonPrimitive)?.content }
            destroyed.chunked(SQL_CHUNK).forEach { messageDao.deleteByRemoteIds(account.id.value, it) }
            removed += destroyed.size
            state = ch.string("newState") ?: state
            val more = (ch["hasMoreChanges"] as? JsonPrimitive)?.booleanOrNull == true
        } while (more)
        saveState(account, state)
        return SyncResult(changed = changed, removed = removed, cursor = null)
    }

    private suspend fun saveState(account: Account, state: String?) {
        if (state != null) folderStateDao.upsert(FolderStateEntity(account.id.value, STATE_KEY, deltaLink = state))
    }

    /** Saves emails (as Email/get returned them) with their labels; returns how many. Drafts are left out. */
    private suspend fun store(account: Account, c: JmapClient, list: List<JsonElement>): Int {
        if (list.isEmpty()) return 0
        val acct = account.id.value
        val boxes = mailboxes(c)
        val pending = pendingOpDao.pendingMessageIds(acct).toSet()
        val rows = mutableListOf<MessageEntity>()
        val labels = mutableListOf<MessageLabelEntity>()
        val emails = list.mapNotNull { it.asObject() }
            .map { e -> e to e.obj("keywords")?.keys.orEmpty() }
            .filter { (_, keywords) -> "\$draft" !in keywords }
        for ((e, keywords) in emails) {
            val row = entity(acct, e, keywords).takeIf { it.id !in pending } ?: continue
            rows += row
            e.obj("mailboxIds")?.keys.orEmpty().mapNotNull(boxes::labelFor).forEach { labels += MessageLabelEntity(row.id, it) }
            if ("\$seen" !in keywords) labels += MessageLabelEntity(row.id, SystemLabels.UNREAD)
            if ("\$flagged" in keywords) labels += MessageLabelEntity(row.id, SystemLabels.STARRED)
        }
        rows.chunked(SQL_CHUNK).forEach { chunk ->
            val ids = chunk.map { it.id }.toSet()
            messageDao.upsertWithLabels(chunk, labels.filter { it.messageId in ids })
        }
        return rows.size
    }

    private fun entity(acct: String, e: JsonObject, keywords: Set<String>): MessageEntity {
        val id = e.string("id").orEmpty()
        val from = addresses(e, "from").firstOrNull()
        fun bracketed(name: String) = e.array(name).mapNotNull { (it as? JsonPrimitive)?.content }.map { "<$it>" }
        return MessageEntity(
            id = "$acct|$id", accountId = acct, threadId = "$acct|${e.string("threadId") ?: id}", remoteId = id,
            fromAddress = from?.address.orEmpty(), fromName = from?.name,
            toLine = addresses(e, "to").joinToString(", ") { it.formatted() },
            subject = e.string("subject").orEmpty(), snippet = e.string("preview").orEmpty(),
            receivedAtMillis = e.string("receivedAt")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0,
            isRead = "\$seen" in keywords, isStarred = "\$flagged" in keywords,
            hasAttachments = (e["hasAttachment"] as? JsonPrimitive)?.booleanOrNull == true,
            ccLine = addresses(e, "cc").joinToString(", ") { it.formatted() },
            replyToLine = addresses(e, "replyTo").joinToString(", ") { it.formatted() },
            messageIdHeader = bracketed("messageId").firstOrNull(),
            referencesHeader = (bracketed("references").ifEmpty { bracketed("inReplyTo") }).joinToString(" ").ifEmpty { null },
            listUnsubscribe = header(e, H_UNSUBSCRIBE),
            listUnsubscribePost = header(e, H_UNSUBSCRIBE_POST),
            authResults = authResults(e),
            autocrypt = header(e, H_AUTOCRYPT),
            readReceiptRequested = e.string(H_RECEIPT) != null,
        )
    }

    /**
     * A header as the server stored it (the raw form, which RFC 8621 allows for every header; List-* headers can't
     * be asked for as text), unfolded onto one line.
     */
    private fun header(e: JsonObject, property: String): String? =
        e.string(property)?.replace(Regex("""\r?\n[ \t]+"""), " ")?.trim()?.ifEmpty { null }

    /** Every one, topmost first: the top one is your own provider's. Asked for alone, the server gives the last. */
    private fun authResults(e: JsonObject): String? = e.array(H_AUTH).mapNotNull { (it as? JsonPrimitive)?.content }
        .map { it.replace(Regex("""\r?\n[ \t]+"""), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null }

    private fun addresses(e: JsonObject, name: String): List<EmailAddress> = e.array(name).mapNotNull { a ->
        val o = a.asObject() ?: return@mapNotNull null
        o.string("email")?.let { EmailAddress(it, o.string("name")?.takeIf(String::isNotBlank)) }
    }

    private suspend fun mailboxes(c: JmapClient): Mailboxes {
        val list = c.call("Mailbox/get" to buildJsonObject { put("ids", JsonNull) }).getValue("c0").array("list").mapNotNull { it.asObject() }
        return Mailboxes(
            byRole = list.mapNotNull { m -> m.string("role")?.let { it to m.string("id").orEmpty() } }.toMap(),
            names = list.associate { it.string("id").orEmpty() to it.string("name").orEmpty() },
        )
    }

    // ---- reading ----

    override suspend fun fetchBody(account: Account, messageId: MessageId) = withClient(account) { c ->
        val row = messageDao.get(messageId.value) ?: return@withClient
        val e = c.call(
            "Email/get" to buildJsonObject {
                put("ids", buildJsonArray { add(row.remoteId) })
                put("properties", buildJsonArray { listOf("bodyValues", "textBody", "htmlBody", "attachments").forEach { add(it) } })
                put("fetchTextBodyValues", true)
                put("fetchHTMLBodyValues", true)
                put("maxBodyValueBytes", MAX_BODY_BYTES)
            },
        ).getValue("c0").array("list").firstOrNull()?.asObject()
        if (e == null) {
            messageDao.delete(listOf(row.id))
            return@withClient
        }
        val values = e.obj("bodyValues")
        fun text(partsName: String, type: String) = e.array(partsName).mapNotNull { it.asObject() }
            .filter { it.string("type").equals(type, ignoreCase = true) }
            .mapNotNull { p -> p.string("partId")?.let { values?.obj(it)?.string("value") } }
            .joinToString("\n").ifEmpty { null }
        val attachments = e.array("attachments").mapNotNull { it.asObject() }
        val calendar = attachments.firstOrNull { it.string("type").equals("text/calendar", ignoreCase = true) }?.string("blobId")
            ?.let { blob -> runCatching { c.download(blob, "invite.ics", "text/calendar").toString(Charsets.UTF_8) }.getOrNull() }
        messageDao.saveBody(
            MessageBodyEntity(row.id, text("htmlBody", "text/html"), text("textBody", "text/plain"), System.currentTimeMillis(), calendar),
            attachments.mapNotNull { a ->
                val blob = a.string("blobId") ?: return@mapNotNull null
                val cid = a.string("cid")?.trim('<', '>')
                AttachmentEntity(
                    id = "${row.id}|$blob", messageId = row.id, remoteId = blob, filename = a.string("name") ?: "attachment",
                    mimeType = a.string("type") ?: "application/octet-stream",
                    sizeBytes = (a["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0,
                    isInline = cid != null && a.string("disposition") != "attachment", contentId = cid,
                )
            },
        )
    }

    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray = withClient(account) { c ->
        val stored = checkNotNull(messageDao.attachment(attachment.id)) { "attachment gone" }
        c.download(stored.remoteId, stored.filename, stored.mimeType)
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = withClient(account) { c ->
        val row = messageDao.get(messageId.value) ?: return@withClient null
        val blob = c.call(
            "Email/get" to buildJsonObject {
                put("ids", buildJsonArray { add(row.remoteId) })
                put("properties", buildJsonArray { add("blobId") })
            },
        ).getValue("c0").array("list").firstOrNull()?.asObject()?.string("blobId") ?: return@withClient null
        c.download(blob, "message.eml", "message/rfc822")
    }

    // ---- changing ----

    override suspend fun apply(account: Account, op: PendingOp) = withClient(account) { c ->
        if (op is PendingOp.Untrash) return@withClient untrash(c, op)
        applyTo(c, if (op is PendingOp.Modify) filed(op) else op)
    }

    /**
     * A message must always be in some mailbox, so leaving the inbox with nowhere else named means Archive, and
     * coming back to the inbox means leaving Archive.
     */
    private fun filed(op: PendingOp.Modify): PendingOp.Modify = when {
        SystemLabels.INBOX in op.removeLabels && op.addLabels.none(SystemLabels::isLocation) -> op.copy(addLabels = op.addLabels + SystemLabels.ARCHIVE)
        SystemLabels.INBOX in op.addLabels -> op.copy(removeLabels = op.removeLabels + SystemLabels.ARCHIVE)
        else -> op
    }

    /** Back to where each message was before it was deleted, if that is still known here; else the inbox. */
    private suspend fun untrash(c: JmapClient, op: PendingOp.Untrash) {
        val boxes = mailboxes(c)
        val inbox = boxes.byRole["inbox"] ?: throw PermanentFailureException("no Inbox mailbox")
        val rows = messageDao.getMany(op.messageIds.map { it.value }).filterNot { it.remoteId.startsWith(LOCAL) }
        val updates = rows.associate { row ->
            val place = SystemLabels.placeOutOfTrash(messageDao.labelsOf(listOf(row.id)).map { it.labelId }.toSet())
            row.remoteId to onlyIn(boxes.idFor(place) ?: inbox)
        }
        if (updates.isNotEmpty()) update(c, updates)
    }

    private suspend fun applyTo(c: JmapClient, op: PendingOp) {
        val rows = messageDao.getMany(op.messageIds.map { it.value }).filterNot { it.remoteId.startsWith(LOCAL) }
        if (rows.isEmpty()) return
        // Archiving needs somewhere to go: an account without an Archive mailbox gets one, as other mail apps do.
        val archiving = op is PendingOp.Modify && SystemLabels.ARCHIVE in op.addLabels
        val boxes = mailboxes(c).let { if (archiving && "archive" !in it.byRole) createArchive(c) else it }
        val patch: JsonObject = when (op) {
            is PendingOp.Modify -> modifyPatch(op, boxes)
            is PendingOp.Trash -> onlyIn(boxes.byRole["trash"] ?: throw PermanentFailureException("no Trash mailbox"))
            is PendingOp.Untrash -> return // see untrash
        }
        if (patch.isNotEmpty()) update(c, rows.associate { it.remoteId to patch })
    }

    private suspend fun update(c: JmapClient, patches: Map<String, JsonObject>) {
        val result = c.call("Email/set" to buildJsonObject { put("update", JsonObject(patches)) }).getValue("c0")
        val failed = result.obj("notUpdated")?.entries.orEmpty().filter { (_, err) -> err.jsonObject.string("type") != "notFound" }
        if (failed.isNotEmpty()) throw PermanentFailureException("server refused: ${failed.first().value}")
    }

    /** A patch that leaves a message in [mailbox] alone. */
    private fun onlyIn(mailbox: String) = buildJsonObject { put("mailboxIds", buildJsonObject { put(mailbox, true) }) }

    /** Makes an "Archive" mailbox with the archive role, and returns the mailboxes as they are now. */
    private suspend fun createArchive(c: JmapClient): Mailboxes {
        val r = c.call(
            "Mailbox/set" to buildJsonObject {
                put("create", buildJsonObject { put("a", buildJsonObject { put("name", "Archive"); put("role", "archive") }) })
            },
        ).getValue("c0")
        r.obj("notCreated")?.takeIf { it.isNotEmpty() }?.let { MailLog.w(TAG, "couldn't create an Archive mailbox: $it") }
        return mailboxes(c)
    }

    /** Read, starred and moves as JMAP patches: "keywords/\$seen", "mailboxIds/<id>". */
    private fun modifyPatch(op: PendingOp.Modify, boxes: Mailboxes): JsonObject = buildJsonObject {
        if (SystemLabels.UNREAD in op.addLabels) put("keywords/\$seen", JsonNull)
        if (SystemLabels.UNREAD in op.removeLabels) put("keywords/\$seen", true)
        if (SystemLabels.STARRED in op.addLabels) put("keywords/\$flagged", true)
        if (SystemLabels.STARRED in op.removeLabels) put("keywords/\$flagged", JsonNull)
        op.addLabels.mapNotNull(boxes::idFor).forEach { put("mailboxIds/$it", true) }
        op.removeLabels.mapNotNull(boxes::idFor).forEach { put("mailboxIds/$it", JsonNull) }
    }

    /**
     * Uploads the message, files it in Drafts, and submits it; once the server has sent it, it moves to Sent. A
     * message the server won't submit throws, so the outbox keeps it.
     */
    override suspend fun send(account: Account, message: OutgoingMessage) = withClient(account) { c ->
        val boxes = mailboxes(c)
        val holding = boxes.byRole["drafts"] ?: boxes.byRole["sent"] ?: throw PermanentFailureException("no Drafts or Sent mailbox")
        val sent = boxes.byRole["sent"]
        val identity = identities(c).let { ids -> ids.firstOrNull { it.second.equals(message.from.address, true) } ?: ids.firstOrNull() }
            ?: throw PermanentFailureException("the server lists no identity to send as")
        val blob = c.upload(MimeBuilder.build(message), "message/rfc822")
        val r = c.call(
            "Email/import" to buildJsonObject {
                put(
                    "emails",
                    buildJsonObject {
                        put(
                            "out",
                            buildJsonObject {
                                put("blobId", blob)
                                put("mailboxIds", buildJsonObject { put(holding, true) })
                                put("keywords", buildJsonObject { put("\$seen", true); put("\$draft", true) })
                            },
                        )
                    },
                )
            },
            "EmailSubmission/set" to buildJsonObject {
                put("create", buildJsonObject { put("send", buildJsonObject { put("emailId", "#out"); put("identityId", identity.first) }) })
                put(
                    "onSuccessUpdateEmail",
                    buildJsonObject {
                        put(
                            "#send",
                            buildJsonObject {
                                put("keywords/\$draft", JsonNull)
                                if (sent != null && sent != holding) {
                                    put("mailboxIds/$holding", JsonNull)
                                    put("mailboxIds/$sent", true)
                                }
                            },
                        )
                    },
                )
            },
        )
        r.getValue("c0").obj("notCreated")?.takeIf { it.isNotEmpty() }?.let { throw PermanentFailureException("server refused the message: $it") }
        r.getValue("c1").obj("notCreated")?.takeIf { it.isNotEmpty() }?.let { throw PermanentFailureException("server refused to send: $it") }
        Unit
    }

    /** (identity ID, address) pairs the account may send as. */
    private suspend fun identities(c: JmapClient): List<Pair<String, String>> =
        c.call("Identity/get" to buildJsonObject { put("ids", JsonNull) }).getValue("c0").array("list").mapNotNull { it.asObject() }
            .mapNotNull { i -> i.string("id")?.let { id -> i.string("email")?.let { id to it } } }

    override suspend fun sendAsAliases(account: Account): List<EmailAddress> = withClient(account) { c ->
        identities(c).map { it.second }.filterNot { it.equals(account.email, true) }.distinct().map { EmailAddress(it) }
    }

    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = withClient(account) { c ->
        val conditions = buildJsonArray {
            if (query.isNotBlank()) add(buildJsonObject { put("text", query) })
            if (filters.from.isNotBlank()) add(buildJsonObject { put("from", filters.from.trim()) })
            if (filters.hasAttachments) add(buildJsonObject { put("hasAttachment", true) })
            if (filters.unread) add(buildJsonObject { put("notKeyword", "\$seen") })
            if (filters.starred) add(buildJsonObject { put("hasKeyword", "\$flagged") })
            filters.since?.let { add(buildJsonObject { put("after", it.toString()) }) }
        }
        if (conditions.isEmpty()) return@withClient emptyList()
        val r = c.call(
            "Email/query" to buildJsonObject {
                put("filter", buildJsonObject { put("operator", "AND"); put("conditions", conditions) })
                put("sort", buildJsonArray { add(buildJsonObject { put("property", "receivedAt"); put("isAscending", false) }) })
                put("limit", SEARCH_LIMIT)
            },
            "Email/get" to buildJsonObject {
                put("#ids", buildJsonObject { put("resultOf", "c0"); put("name", "Email/query"); put("path", "/ids") })
                put("properties", HEADER_PROPERTIES)
            },
        )
        val list = r.getValue("c1").array("list")
        store(account, c, list)
        list.mapNotNull { it.asObject()?.string("id") }.map { MessageId("${account.id.value}|$it") }
    }

    override suspend fun listFolders(account: Account): List<RemoteFolder> = withClient(account) { c ->
        val boxes = mailboxes(c)
        val system = boxes.byRole.values.toSet()
        boxes.names.filterKeys { it !in system }.map { (id, name) -> RemoteFolder(SystemLabels.FOLDER_PREFIX + id, name, isLabel = false) }
            .sortedBy { it.name.lowercase() }
    }

    override suspend fun createFolder(account: Account, name: String): RemoteFolder = withClient(account) { c ->
        val clean = name.trim()
        if (mailboxes(c).names.values.any { it.equals(clean, ignoreCase = true) }) throw FolderExistsException(clean)
        val r = c.call("Mailbox/set" to buildJsonObject { put("create", buildJsonObject { put("n", buildJsonObject { put("name", clean) }) }) })
            .getValue("c0")
        r.obj("notCreated")?.takeIf { it.isNotEmpty() }?.let { throw PermanentFailureException("server refused the folder: $it") }
        val id = r.obj("created")?.get("n")?.jsonObject?.string("id") ?: throw PermanentFailureException("server gave the folder no id")
        RemoteFolder(SystemLabels.FOLDER_PREFIX + id, clean, isLabel = false)
    }

    override suspend fun renameFolder(account: Account, labelId: String, name: String): RemoteFolder = withClient(account) { c ->
        val id = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val clean = name.trim()
        if (mailboxes(c).names.any { (other, n) -> other != id && n.equals(clean, ignoreCase = true) }) throw FolderExistsException(clean)
        val r = c.call("Mailbox/set" to buildJsonObject { put("update", buildJsonObject { put(id, buildJsonObject { put("name", clean) }) }) })
            .getValue("c0")
        r.obj("notUpdated")?.takeIf { it.isNotEmpty() }?.let { throw PermanentFailureException("server refused the new name: $it") }
        RemoteFolder(labelId, clean, isLabel = false)
    }

    /** onDestroyRemoveEmails false: the server refuses (mailboxHasEmail) rather than deleting mail with the folder. */
    override suspend fun deleteFolder(account: Account, labelId: String) = withClient(account) { c ->
        val id = labelId.removePrefix(SystemLabels.FOLDER_PREFIX)
        val r = c.call(
            "Mailbox/set" to buildJsonObject {
                put("destroy", buildJsonArray { add(id) })
                put("onDestroyRemoveEmails", false)
            },
        ).getValue("c0")
        val error = r.obj("notDestroyed")?.get(id)?.jsonObject?.string("type") ?: return@withClient
        when (error) {
            "notFound" -> Unit
            "mailboxHasEmail", "mailboxHasChild" -> throw FolderNotEmptyException()
            else -> throw PermanentFailureException("server refused to delete the folder: $error")
        }
    }

    override suspend fun serverBlockingAvailable(account: Account): Boolean = withClient(account) { c -> JmapSieve(c).available() }

    /** Through JMAP Sieve, where the server has it: blocked senders' mail goes to Trash as it arrives. */
    override suspend fun setServerBlocked(account: Account, addresses: Set<String>) = withClient(account) { c ->
        val boxes = mailboxes(c)
        val trash = boxes.byRole["trash"]?.let { boxes.names[it] }
        JmapSieve(c).setBlocked(addresses, trash)
    }

    /** New mail pushed by the server while the app listens; ends quietly if the server has no push. */
    override fun inboxChanges(account: Account): Flow<Unit> = kotlinx.coroutines.flow.flow {
        val c = client(account)
        c.changes().catch { MailLog.w(TAG, "push stopped", it) }.collect { emit(Unit) }
    }

    override suspend fun signOut(account: Account) = tokenStore.remove(account.id.value)

    // ---- drafts on the server, so a message started here can be finished elsewhere ----

    override suspend fun saveDraft(account: Account, message: OutgoingMessage, replaces: String?): RemoteDraft? = withClient(account) { c ->
        val drafts = mailboxes(c).byRole["drafts"] ?: return@withClient null
        val blob = c.upload(MimeBuilder.build(message), "message/rfc822")
        val r = c.call(
            "Email/import" to buildJsonObject {
                put(
                    "emails",
                    buildJsonObject {
                        put(
                            "d",
                            buildJsonObject {
                                put("blobId", blob)
                                put("mailboxIds", buildJsonObject { put(drafts, true) })
                                put("keywords", buildJsonObject { put("\$draft", true); put("\$seen", true) })
                            },
                        )
                    },
                )
            },
        ).getValue("c0")
        val id = r.obj("created")?.obj("d")?.string("id") ?: return@withClient null
        // The new copy is saved before the old one goes, so a failure never loses the draft.
        replaces?.takeIf { it != id }?.let { old -> runCatching { destroy(c, old) } }
        RemoteDraft(id, blob)
    }

    override suspend fun deleteDraft(account: Account, remoteId: String) = withClient(account) { c -> destroy(c, remoteId) }

    override suspend fun listDrafts(account: Account): List<RemoteDraft>? = withClient(account) { c ->
        val drafts = mailboxes(c).byRole["drafts"] ?: return@withClient null
        c.call(
            "Email/query" to buildJsonObject { put("filter", buildJsonObject { put("inMailbox", drafts) }); put("limit", DRAFTS_LIMIT) },
            "Email/get" to buildJsonObject {
                put("#ids", buildJsonObject { put("resultOf", "c0"); put("name", "Email/query"); put("path", "/ids") })
                put("properties", buildJsonArray { add("id"); add("blobId") })
            },
        ).getValue("c1").array("list").mapNotNull { it.asObject() }
            .mapNotNull { d -> d.string("id")?.let { RemoteDraft(it, d.string("blobId").orEmpty()) } }
    }

    override suspend fun fetchDraft(account: Account, remoteId: String): ByteArray? = withClient(account) { c ->
        val blob = c.call(
            "Email/get" to buildJsonObject { put("ids", buildJsonArray { add(remoteId) }); put("properties", buildJsonArray { add("blobId") }) },
        ).getValue("c0").array("list").firstOrNull()?.asObject()?.string("blobId") ?: return@withClient null
        c.download(blob, "draft.eml", "message/rfc822")
    }

    /** Deletes an email for good (drafts don't go through Trash). Already gone is fine. */
    private suspend fun destroy(c: JmapClient, id: String) {
        c.call("Email/set" to buildJsonObject { put("destroy", buildJsonArray { add(id) }) })
    }

    // ---- out-of-office (JMAP's VacationResponse) ----

    override suspend fun autoReply(account: Account): AutoReply = withClient(account) { c ->
        val v = c.call("VacationResponse/get" to buildJsonObject { put("ids", buildJsonArray { add(SINGLETON) }) })
            .getValue("c0").array("list").firstOrNull()?.asObject()
        val ends = v?.string("toDate")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        AutoReply(
            enabled = (v?.get("isEnabled") as? JsonPrimitive)?.booleanOrNull == true && (ends == null || ends > System.currentTimeMillis()),
            subject = v?.string("subject").orEmpty(),
            message = v?.string("textBody").orEmpty(),
            endsAtMillis = ends,
        )
    }

    override suspend fun setAutoReply(account: Account, reply: AutoReply) = withClient(account) { c ->
        val r = c.call(
            "VacationResponse/set" to buildJsonObject {
                put(
                    "update",
                    buildJsonObject {
                        put(
                            SINGLETON,
                            buildJsonObject {
                                put("isEnabled", reply.enabled)
                                put("subject", reply.subject.ifBlank { null })
                                put("textBody", reply.message)
                                put("fromDate", JsonNull)
                                put("toDate", reply.endsAtMillis?.let { Instant.ofEpochMilli(it).toString() })
                            },
                        )
                    },
                )
            },
        ).getValue("c0")
        r.obj("notUpdated")?.takeIf { it.isNotEmpty() }?.let { throw PermanentFailureException("server refused the reply: $it") }
        Unit
    }

    // ---- connection ----

    @Suppress("ThrowsCount") // gone, never set up, or signed out: each one is handled differently
    private suspend fun client(account: Account): JmapClient {
        val entity = accountDao.get(account.id.value) ?: throw PermanentFailureException("account removed")
        val config = entity.serverConfig?.let(JmapConfig::fromJson) ?: throw ReauthRequiredException(account.id)
        val secret = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        return clientFor(config, secret)
    }

    private suspend fun <T> withClient(account: Account, block: suspend (JmapClient) -> T): T {
        val c = client(account)
        return try {
            block(c)
        } catch (e: JmapAuthException) {
            throw ReauthRequiredException(account.id, e)
        }
    }

    companion object {
        private const val TAG = "JmapEngine"
        private const val STATE_KEY = "jmap:Email"

        /** Messages that exist only on the phone (none yet; reserved so they're never mistaken for server ones). */
        private const val LOCAL = "local:"
        private const val SQL_CHUNK = 200
        private const val FULL_LIMIT = 1000
        private const val CHANGES_PAGE = 500
        private const val SEARCH_LIMIT = 50
        private const val DRAFTS_LIMIT = 500
        private const val SINGLETON = "singleton"
        private const val MAX_BODY_BYTES = 2_000_000
        private const val H_UNSUBSCRIBE = "header:List-Unsubscribe:asRaw"
        private const val H_UNSUBSCRIBE_POST = "header:List-Unsubscribe-Post:asRaw"
        private const val H_AUTH = "header:Authentication-Results:asRaw:all"
        private const val H_AUTOCRYPT = "header:Autocrypt:asRaw"
        private const val H_RECEIPT = "header:Disposition-Notification-To:asRaw"

        private val HEADER_PROPERTIES = buildJsonArray {
            listOf(
                "id", "threadId", "mailboxIds", "keywords", "from", "to", "cc", "replyTo", "subject", "receivedAt",
                "hasAttachment", "preview", "messageId", "inReplyTo", "references",
                H_UNSUBSCRIBE, H_UNSUBSCRIBE_POST, H_AUTH, H_AUTOCRYPT, H_RECEIPT,
            ).forEach { add(it) }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class JmapModule {
    @Binds
    @IntoSet
    abstract fun bindEngine(engine: JmapEngine): MailEngine
}
