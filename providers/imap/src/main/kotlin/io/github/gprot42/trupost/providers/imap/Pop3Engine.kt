package io.github.gprot42.trupost.providers.imap

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.SyncResult
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.util.Properties
import javax.inject.Inject
import javax.inject.Singleton

/**
 * POP3 accounts. The server only has an inbox and no state beyond "this message exists", so:
 * - each sync looks at the list of unique IDs (UIDL) and fetches the headers of messages it hasn't seen;
 * - read, starred, archived, labelled and deleted are kept on this phone only (POP3 can't store them);
 * - messages stay on the server unless the account's setting says to remove them, once downloaded or when
 *   deleted here ([Pop3Removal]); a message is removed only after the phone keeps the whole of it ([Pop3Copies]);
 * - a message that disappears from the server (deleted elsewhere) disappears here too, unless the phone keeps it;
 * - sending goes through SMTP, and the copy of what you sent is kept on the phone, as POP3 has no Sent folder.
 */
@Singleton
class Pop3Engine @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val tokenStore: TokenStore,
    private val copies: Pop3Copies,
) : MailEngine {
    override val provider = Provider.POP3

    override suspend fun initialSync(account: Account, window: Duration) {
        sync(account, window)
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult = sync(account, window)

    private suspend fun sync(account: Account, window: Duration): SyncResult = withClient(account) { c, config ->
        val acct = account.id.value
        val onServer = c.uids()
        val fromServer = messageDao.remoteIdsWithPrefix(acct, PREFIX).map { it.removePrefix(PREFIX) }.toSet()
        val kept = messageDao.remoteIdsWithPrefix(acct, KEPT).map { it.removePrefix(KEPT) }.toSet()
        val trashed = messageDao.remoteIdsWithLabel(acct, SystemLabels.TRASH, PREFIX).map { it.removePrefix(PREFIX) }.toSet()
        val plan = Pop3Plan.plan(onServer, fromServer, kept, trashed, config.pop3Removal, MAX_NEW_PER_SYNC)

        // Gone from the server (deleted from another device): gone here too. Mail you sent, or kept here, stays.
        if (plan.gone.isNotEmpty()) plan.gone.map(::remoteId).chunked(SQL_CHUNK).forEach { messageDao.deleteByRemoteIds(acct, it) }
        val since = System.currentTimeMillis() - window.toMillis()
        val added = addFromHeaders(acct, c, plan.fetchHeaders, since) + keepWhole(acct, c, plan.fetchWhole, since)
        // Only what the phone now keeps whole is ever removed from the server, and only if it is the same message.
        val keptHere = plan.removeFromServer.filter { copies.has(acct, it) }.toSet()
        val removable = sameAsKept(acct, c, keptHere, keptNow = plan.fetchWhole.toSet())
        if (removable.isNotEmpty()) MailLog.d(TAG, "removed ${c.delete(removable)} from the server")
        copies.keepOnly(acct, messageDao.remoteIdsWithPrefix(acct, KEPT).map { it.removePrefix(KEPT) }.toSet())
        if (added > 0 || plan.gone.isNotEmpty()) MailLog.d(TAG, "$added new, ${plan.gone.size} gone")
        SyncResult(changed = added, removed = plan.gone.size, cursor = null)
    }

    /**
     * Of [uids], the ones whose server copy is the message the phone keeps. Servers aren't meant to reuse a unique
     * ID, but one that was reset (or restored from a backup) can: then a new, unseen message would carry the ID of
     * one kept here, and must not be deleted. Messages fetched whole in this very sync ([keptNow]) are certainly
     * the same.
     */
    private suspend fun sameAsKept(acct: String, c: Pop3Client, uids: Set<String>, keptNow: Set<String>): Set<String> {
        val toCheck = uids - keptNow
        if (toCheck.isEmpty()) return uids
        val onServer = c.headers(toCheck)
        val same = toCheck.filter { uid ->
            val kept = messageDao.get("$acct|${remoteId(uid)}") ?: return@filter false
            val server = onServer[uid] ?: return@filter false
            val sameId = kept.messageIdHeader != null && kept.messageIdHeader == server.messageId
            val sameLooks = kept.messageIdHeader == null && server.messageId == null &&
                kept.subject == server.subject && kept.receivedAtMillis == server.receivedAt
            (sameId || sameLooks).also { if (!it) MailLog.w(TAG, "the server reused an ID for a different message; not removing it") }
        }
        return keptNow.intersect(uids) + same
    }

    /** New mail as headers only; bodies and attachments come from the server when opened. */
    private suspend fun addFromHeaders(acct: String, c: Pop3Client, uids: List<String>, since: Long): Int {
        if (uids.isEmpty()) return 0
        val pending = pendingOpDao.pendingMessageIds(acct).toSet()
        val rows = c.headers(uids.toSet()).filterValues { it.receivedAt >= since }.map { (uid, m) -> entity(acct, uid, m) }
            .filter { it.id !in pending }
        rows.chunked(SQL_CHUNK).forEach { chunk ->
            val labels = chunk.flatMap { listOf(MessageLabelEntity(it.id, SystemLabels.INBOX), MessageLabelEntity(it.id, SystemLabels.UNREAD)) }
            messageDao.upsertWithLabels(chunk, labels)
        }
        return rows.size
    }

    /**
     * Messages fetched whole and kept on the phone, so the server copy can go: new ones arrive in the inbox, ones
     * already here (headers only until now) just change where they are read from.
     */
    private suspend fun keepWhole(acct: String, c: Pop3Client, uids: List<String>, since: Long): Int {
        var added = 0
        // In small batches: whole messages can be large.
        for ((uid, raw) in uids.chunked(WHOLE_BATCH).asSequence().flatMap { c.raws(it.toSet()).entries.map { e -> e.key to e.value } }) {
            val existing = messageDao.get("$acct|${remoteId(uid)}")
            val parsed = parse(raw)
            if (existing == null && MimeReading.headers(parsed, 0, seen = false, flagged = false).receivedAt < since) continue
            copies.save(acct, uid, raw)
            if (existing != null) {
                messageDao.updateRemoteId(existing.id, KEPT + uid)
            } else {
                val row = entity(acct, uid, MimeReading.headers(parsed, 0, seen = false, flagged = false)).copy(remoteId = KEPT + uid)
                val labels = listOf(SystemLabels.INBOX, SystemLabels.UNREAD).map { MessageLabelEntity(row.id, it) }
                messageDao.upsertWithLabels(listOf(row), labels)
                saveBody(row, MimeReading.body(parsed))
                added++
            }
        }
        return added
    }

    private fun parse(raw: ByteArray) = MimeMessage(Session.getInstance(Properties()), raw.inputStream())

    private fun entity(acct: String, uid: String, m: ImapMessage): MessageEntity {
        val ref = if (uid.startsWith("sent:")) uid else remoteId(uid)
        return MessageEntity(
            id = "$acct|$ref", accountId = acct, threadId = "$acct|t|${ImapEngine.threadRoot(m, ref)}", remoteId = ref,
            fromAddress = m.from?.address.orEmpty(), fromName = m.from?.name, toLine = m.to, subject = m.subject, snippet = "",
            receivedAtMillis = m.receivedAt, isRead = false, isStarred = false, hasAttachments = m.hasAttachments,
            ccLine = m.cc, replyToLine = m.replyTo, messageIdHeader = m.messageId, referencesHeader = m.references,
            listUnsubscribe = m.listUnsubscribe, listUnsubscribePost = m.listUnsubscribePost, authResults = m.authResults,
            autocrypt = m.autocrypt, readReceiptRequested = m.readReceiptRequested,
        )
    }

    override suspend fun fetchBody(account: Account, messageId: MessageId) {
        val row = messageDao.get(messageId.value) ?: return
        val body = keptCopy(row)?.let { MimeReading.body(parse(it)) }
            ?: withClient(account) { c, _ -> uidOf(row)?.let(c::body) }
            ?: return
        saveBody(row, body)
    }

    /** The whole message, if the phone keeps it. */
    private suspend fun keptCopy(row: MessageEntity): ByteArray? =
        row.remoteId.takeIf { it.startsWith(KEPT) }?.let { copies.read(row.accountId, it.removePrefix(KEPT)) }

    private suspend fun saveBody(row: MessageEntity, body: ImapBody) {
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

    override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray {
        val row = checkNotNull(messageDao.get(attachment.messageId.value)) { "message gone" }
        val stored = checkNotNull(messageDao.attachment(attachment.id)) { "attachment gone" }
        keptCopy(row)?.let { return MimeReading.part(parse(it), stored.remoteId) }
        return withClient(account) { c, _ ->
            val uid = uidOf(row) ?: throw PermanentFailureException("only on this phone")
            c.part(uid, stored.remoteId) ?: throw PermanentFailureException("message no longer on server")
        }
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? {
        val row = messageDao.get(messageId.value) ?: return null
        return keptCopy(row) ?: withClient(account) { c, _ -> uidOf(row)?.let(c::raw) }
    }

    /**
     * Read, starred, moved: POP3 can't store any of it, and it is already done on the phone. Deleting removes the
     * server copy if the account's setting says so, after keeping the whole message here (so it can come back out
     * of Trash).
     */
    override suspend fun apply(account: Account, op: PendingOp) {
        if (op !is PendingOp.Trash) return
        withClient(account) { c, config ->
            if (config.pop3Removal != Pop3Removal.WHEN_DELETED) return@withClient
            val rows = op.messageIds.mapNotNull { messageDao.get(it.value) }
            val uids = rows.mapNotNull { row -> uidOf(row)?.let { row to it } }.mapNotNull { (row, uid) ->
                val raw = c.raw(uid) ?: return@mapNotNull null
                copies.save(account.id.value, uid, raw)
                messageDao.updateRemoteId(row.id, KEPT + uid)
                uid
            } + rows.mapNotNull { it.remoteId.takeIf { r -> r.startsWith(KEPT) }?.removePrefix(KEPT) }
            c.delete(uids.toSet())
        }
    }

    override suspend fun send(account: Account, message: OutgoingMessage) = withContext(Dispatchers.IO) {
        val entity = accountDao.get(account.id.value) ?: throw PermanentFailureException("account removed")
        val config = entity.serverConfig?.let(ImapConfig::fromJson) ?: throw ReauthRequiredException(account.id)
        val password = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        val raw = MimeBuilder.build(message)
        try {
            // SMTP only: the IMAP side of this client is never opened.
            ImapClient(config, password).use { it.send(raw) }
        } catch (e: AuthenticationFailedException) {
            throw ReauthRequiredException(account.id, e)
        }
        keepSentCopy(account, raw, message)
    }

    /** POP3 has no Sent folder: what you send is kept on the phone, threaded with the conversation it answers. */
    private suspend fun keepSentCopy(account: Account, raw: ByteArray, message: OutgoingMessage) {
        val acct = account.id.value
        val parsed = MimeReading.headers(MimeMessage(Session.getInstance(Properties()), raw.inputStream()), 0, seen = true, flagged = false)
        val ref = "sent:${parsed.messageId ?: System.nanoTime()}"
        val id = "$acct|$ref"
        messageDao.upsertWithLabels(
            listOf(entity(acct, ref, parsed).copy(id = id, remoteId = ref, isRead = true, snippet = message.body.take(SNIPPET_LENGTH))),
            listOf(MessageLabelEntity(id, SystemLabels.SENT)),
        )
        messageDao.saveBody(MessageBodyEntity(id, message.html, message.body, System.currentTimeMillis()), emptyList())
    }

    /** No server search in POP3; the phone's own search covers what has been downloaded. */
    override suspend fun search(account: Account, query: String, filters: SearchFilters): List<MessageId> = emptyList()

    override suspend fun signOut(account: Account) {
        tokenStore.remove(account.id.value)
        copies.removeAccount(account.id.value)
    }

    private fun uidOf(row: MessageEntity): String? = row.remoteId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)

    private suspend fun <T> withClient(account: Account, block: suspend (Pop3Client, ImapConfig) -> T): T = withContext(Dispatchers.IO) {
        val entity = accountDao.get(account.id.value) ?: throw PermanentFailureException("account removed")
        val config = entity.serverConfig?.let(ImapConfig::fromJson) ?: throw ReauthRequiredException(account.id)
        val password = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        val client = Pop3Client(config, password)
        try {
            block(client, config)
        } catch (e: AuthenticationFailedException) {
            throw ReauthRequiredException(account.id, e)
        } finally {
            client.close()
        }
    }

    companion object {
        private const val TAG = "Pop3Engine"

        /** Server messages are "pop3:<UIDL>"; anything else (sent mail) exists only on the phone. */
        const val PREFIX = "pop3:"

        /** Messages the phone keeps whole ([Pop3Copies]): read from there, and safe to remove from the server. */
        const val KEPT = "pop3kept:"
        private const val SQL_CHUNK = 200
        private const val WHOLE_BATCH = 20
        private const val SNIPPET_LENGTH = 200

        /** A first sync of a large mailbox fetches the newest this many headers; later syncs only see what's new. */
        private const val MAX_NEW_PER_SYNC = 500

        fun remoteId(uid: String) = PREFIX + uid
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class Pop3Module {
    @Binds
    @IntoSet
    abstract fun bindEngine(engine: Pop3Engine): MailEngine
}
