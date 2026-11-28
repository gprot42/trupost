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
 * - read, starred, archived, labelled and deleted are kept on this phone only (POP3 can't store them), and
 *   messages are never deleted from the server, so other devices still get them;
 * - a message that disappears from the server (deleted elsewhere) disappears here too;
 * - sending goes through SMTP, and the copy of what you sent is kept on the phone, as POP3 has no Sent folder.
 */
@Singleton
class Pop3Engine @Inject constructor(
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val tokenStore: TokenStore,
) : MailEngine {
    override val provider = Provider.POP3

    override suspend fun initialSync(account: Account, window: Duration) {
        sync(account, window)
    }

    override suspend fun deltaSync(account: Account, window: Duration): SyncResult = sync(account, window)

    private suspend fun sync(account: Account, window: Duration): SyncResult = withClient(account) { c, _ ->
        val acct = account.id.value
        val onServer = c.uids()
        val known = messageDao.remoteIdsWithPrefix(acct, PREFIX).toSet()
        // Gone from the server (deleted from another device): gone here too. Mail you sent lives only here.
        val gone = known - onServer.map(::remoteId).toSet()
        if (gone.isNotEmpty()) gone.chunked(SQL_CHUNK).forEach { messageDao.deleteByRemoteIds(acct, it) }
        // New ones, the newest first when there are many, as far back as the sync window reaches.
        val since = System.currentTimeMillis() - window.toMillis()
        val fresh = onServer.filter { remoteId(it) !in known }.takeLast(MAX_NEW_PER_SYNC)
        val headers = if (fresh.isEmpty()) emptyMap() else c.headers(fresh.toSet())
        val pending = pendingOpDao.pendingMessageIds(acct).toSet()
        val rows = headers.filterValues { it.receivedAt >= since }.map { (uid, m) -> entity(acct, uid, m) }.filter { it.id !in pending }
        rows.chunked(SQL_CHUNK).forEach { chunk ->
            val labels = chunk.flatMap { listOf(MessageLabelEntity(it.id, SystemLabels.INBOX), MessageLabelEntity(it.id, SystemLabels.UNREAD)) }
            messageDao.upsertWithLabels(chunk, labels)
        }
        if (rows.isNotEmpty() || gone.isNotEmpty()) MailLog.d(TAG, "${rows.size} new, ${gone.size} gone")
        SyncResult(changed = rows.size, removed = gone.size, cursor = null)
    }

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

    override suspend fun fetchBody(account: Account, messageId: MessageId) = withClient(account) { c, _ ->
        val row = messageDao.get(messageId.value) ?: return@withClient
        val uid = uidOf(row) ?: return@withClient
        val body = c.body(uid) ?: return@withClient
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
        val uid = uidOf(row) ?: throw PermanentFailureException("only on this phone")
        c.part(uid, stored.remoteId) ?: throw PermanentFailureException("message no longer on server")
    }

    override suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = withClient(account) { c, _ ->
        messageDao.get(messageId.value)?.let(::uidOf)?.let(c::raw)
    }

    /** Read, starred, moved, deleted: POP3 can't store any of it, and it is already done on the phone. */
    override suspend fun apply(account: Account, op: PendingOp) = Unit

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

    override suspend fun signOut(account: Account) = tokenStore.remove(account.id.value)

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
        private const val SQL_CHUNK = 200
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
