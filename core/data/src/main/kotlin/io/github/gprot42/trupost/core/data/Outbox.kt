package io.github.gprot42.trupost.core.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPurpose
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.DraftDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.DraftAttachmentEntity
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.DraftWithAttachments
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.html.ComposeHtml
import io.github.gprot42.trupost.core.html.InlinePictures
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.mime.ReplyBuilder
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Draft
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class ReplyMode { REPLY, REPLY_ALL, FORWARD }

sealed interface SendCheck {
    data object Ok : SendCheck
    data object NoRecipients : SendCheck
    data class InvalidAddresses(val addresses: List<String>) : SendCheck
}

/**
 * Drafts and the outbox. Sending is: validate → mark QUEUED → a worker sends after the undo delay.
 * Undo flips QUEUED back to DRAFT atomically, so a message can never be both undone and sent.
 */
@Singleton
@Suppress("TooManyFunctions") // one function for each thing done to a draft
class DraftRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val draftDao: DraftDao,
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val mail: MailRepository,
    private val settings: SettingsRepository,
    private val pgp: PgpRepository,
    private val smime: SmimeRepository,
    private val crypto: MailCrypto,
) {
    private val workManager = WorkManager.getInstance(context)

    val drafts: Flow<List<Draft>> = draftDao.observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun get(id: String): Draft? = draftDao.get(id)?.toModel()

    /**
     * The HTML part for [draft], or null if plain text says it all. A reply whose quote was left alone shows the
     * original as it looked; an edited quote goes out exactly as edited.
     */
    /** The draft as a message ready to send, or to keep on the server as a draft. */
    internal suspend fun outgoing(row: DraftWithAttachments, account: Account): OutgoingMessage {
        val kept = row.draft
        // A draft kept encrypted (to yourself) is one to send encrypted: open it, then seal the whole content,
        // attachments included, for its recipients, with whichever standard all of them can read.
        if (!crypto.isSealed(kept.body)) return readable(row, kept, account)
        if (pgp.securityKey(account.id.value) != null) return presealed(row, account)
        return try {
            val opened = SealedDraft.split(crypto.openDraft(kept.body) ?: unreadableDraft(), kept.bodyHtml)
            sealed(readable(row, kept.copy(body = opened.text, bodyHtml = opened.html), account), account)
        } catch (e: MissingPgpKeyException) {
            // Retrying can't help: the key or certificate has to be there first.
            throw PermanentFailureException(e.message.orEmpty(), e)
        }
    }

    /**
     * An encrypted message from an account whose key is on a security key, as sealed when Send was tapped
     * ([sealWithSecurityKey]); the key isn't here now to do it.
     */
    private suspend fun presealed(row: DraftWithAttachments, account: Account): OutgoingMessage {
        val file = sealedFile(row.draft.id)
        val stored = withContext(Dispatchers.IO) { file.takeIf { it.exists() }?.readText() }
            ?: throw PermanentFailureException("This encrypted message needs your security key: open it and send it again")
        val bare = readable(row, row.draft.copy(body = ""), account).copy(body = "", html = null, attachments = emptyList())
        val sealed = stored.substringAfter('\n')
        return if (stored.startsWith(SEALED_SMIME)) bare.copy(smimeEncrypted = sealed) else bare.copy(pgpEncrypted = sealed)
    }

    /**
     * For an account whose OpenPGP key is on a security key: seals the draft for its recipients now, while the
     * person is here to present the key (to open the draft kept encrypted, and to sign). Nothing to do for other
     * drafts. Throws [io.github.gprot42.trupost.core.data.securitykey.SecurityKeyCancelledException] if they give up.
     */
    suspend fun sealWithSecurityKey(id: String) {
        val row = draftDao.get(id) ?: return
        val kept = row.draft
        val account = accountDao.get(kept.accountId)?.toModel() ?: return
        if (!crypto.isSealed(kept.body) || pgp.securityKey(account.id.value) == null) return
        val everyone = (EmailAddress.parseList(kept.toLine) + EmailAddress.parseList(kept.ccLine) + EmailAddress.parseList(kept.bccLine))
            .map { it.address }
        val sealedBody = kept.body.toByteArray()
        val stored = when (crypto.methodFor(account.id.value, everyone)) {
            CryptoMethod.PGP -> SEALED_PGP + "\n" + pgp.encryptWithSecurityKey(account.id.value, everyone) { decrypt ->
                val opened = SealedDraft.split(decrypt(sealedBody).toString(Charsets.UTF_8), kept.bodyHtml)
                MimeBuilder.buildContent(readable(row, kept.copy(body = opened.text, bodyHtml = opened.html), account))
            }
            CryptoMethod.SMIME -> {
                val plain = pgp.decryptWithSecurityKey(account.id.value, sealedBody, SecurityKeyPurpose.SEND).plain.toString(Charsets.UTF_8)
                val opened = SealedDraft.split(plain, kept.bodyHtml)
                val content = MimeBuilder.buildContent(readable(row, kept.copy(body = opened.text, bodyHtml = opened.html), account))
                SEALED_SMIME + "\n" + smime.sealFor(account.id.value, everyone, content)
            }
            null -> throw MissingPgpKeyException(crypto.missing(everyone))
        }
        withContext(Dispatchers.IO) { sealedFile(id).apply { parentFile?.mkdirs() }.writeText(stored) }
    }

    /** A sealed copy is only good for the draft as it was: any change throws it away. */
    private suspend fun forgetSealed(id: String) = withContext(Dispatchers.IO) { sealedFile(id).delete() }

    private fun sealedFile(id: String) = File(draftDir(id), ".sealed-for-sending")

    private fun unreadableDraft(): Nothing = throw MissingPgpKeyException(listOf("the encrypted draft itself"))

    /** [inner] with its whole content encrypted for its recipients, by whichever standard all of them can read. */
    private suspend fun sealed(inner: OutgoingMessage, account: Account): OutgoingMessage {
        val everyone = (inner.to + inner.cc + inner.bcc).map { it.address }
        val content = MimeBuilder.buildContent(inner)
        val bare = inner.copy(body = "", html = null, attachments = emptyList())
        return when (crypto.methodFor(account.id.value, everyone)) {
            CryptoMethod.PGP -> bare.copy(pgpEncrypted = pgp.encryptFor(account.id.value, everyone, content))
            CryptoMethod.SMIME -> bare.copy(smimeEncrypted = smime.sealFor(account.id.value, everyone, content))
            null -> throw MissingPgpKeyException(crypto.missing(everyone))
        }
    }

    /** True for a draft whose text is kept encrypted, which marks it as a message to send encrypted. */
    internal fun isEncrypted(draft: DraftEntity): Boolean = crypto.isSealed(draft.body)

    private suspend fun readable(row: DraftWithAttachments, d: DraftEntity, account: Account): OutgoingMessage {
        // Pictures placed in the text: their markers become the pictures in the formatted version.
        val pictureIds = row.attachments.mapNotNull { it.contentId }
        val markers = pictureIds.mapNotNull(InlinePictures::markerFor).any { it in d.body }
        val (html, placed) = htmlFor(d, forceHtml = markers)?.let { InlinePictures.place(it, pictureIds) } ?: (null to emptySet())
        return OutgoingMessage(
            // An alias without its own name goes out under the account's name.
            from = d.fromAlias?.let(EmailAddress::parseOne)?.let { it.copy(name = it.name ?: account.displayName) }
                ?: EmailAddress(account.email, account.displayName),
            to = EmailAddress.parseList(d.toLine),
            cc = EmailAddress.parseList(d.ccLine),
            bcc = EmailAddress.parseList(d.bccLine),
            subject = d.subject,
            body = d.body,
            html = html,
            inReplyTo = d.inReplyToHeader,
            references = d.referencesHeader?.split(' ')?.filter { it.isNotBlank() }.orEmpty(),
            threadRemoteId = d.threadRemoteId,
            // A picture whose marker was deleted from the text still goes, as an ordinary attachment.
            attachments = row.attachments.map { OutgoingAttachment(it.filename, it.mimeType, it.path, it.contentId?.takeIf { id -> id in placed }) },
            messageId = messageIdFor(d, account),
        ).let { message -> message.copy(autocrypt = pgp.autocryptHeader(account, message.from.address)) }
    }

    /**
     * The same Message-ID every time this draft is sent, so a retry is recognisably the same message and replies can
     * be matched to it (follow-up reminders).
     */
    internal fun messageIdFor(d: DraftEntity, account: Account): String {
        val from = d.fromAlias?.let(EmailAddress::parseOne)?.address ?: account.email
        return "<${d.id}@${from.substringAfter('@', "localhost")}>"
    }

    /** Drafts open on the compose screen right now. Sync leaves them alone: the screen holds the newest text. */
    private val editing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun opened(id: String) { editing += id }
    fun closed(id: String) { editing -= id }
    internal fun isOpen(id: String) = id in editing

    internal suspend fun htmlFor(draft: DraftEntity, forceHtml: Boolean = false): String? {
        val answered = draft.inReplyToHeader?.let { messageDao.bodyByHeader(draft.accountId, it) }
        val original = answered?.let { body ->
            val text = body.plainText?.takeIf(String::isNotBlank) ?: body.html?.let(HtmlSanitizer::toPlainText).orEmpty()
            ComposeHtml.Original(body.html, text.trimEnd().lines().map { "> $it" })
        }
        return ComposeHtml.forSending(draft.bodyHtml, draft.body, original, forceHtml)
    }

    /**
     * A reply typed into a notification: the usual reply (recipients, subject, threading, signature, quote) with
     * [text] at the top, sent after the undo delay like any other. With [encrypt] (the conversation was encrypted)
     * it is kept sealed, so it goes out encrypted. If it can't be sealed, or it isn't known whether the conversation
     * is encrypted ([encrypt] is null), nothing is sent: it waits in the inbox as "couldn't send", to open and decide.
     */
    suspend fun replyFromNotification(messageId: MessageId, text: String, encrypt: Boolean?): Int {
        val draft = createReply(messageId, ReplyMode.REPLY)
        val row = checkNotNull(draftDao.get(draft.id)).draft
        val plain = text.trim() + "\n" + row.body
        val body = when (encrypt) {
            true -> crypto.sealDraft(row.accountId, plain)
            false -> plain
            null -> null
        }
        draftDao.upsert(row.copy(body = body ?: plain, bodyHtml = null, updatedAtMillis = System.currentTimeMillis()))
        if (body == null) {
            draftDao.setStatus(draft.id, DraftEntity.STATUS_FAILED, SendWorker.ERROR_NOT_ENCRYPTED)
            return 0
        }
        return send(draft.id)
    }

    suspend fun createNew(accountId: AccountId): Draft {
        val account = checkNotNull(accountDao.get(accountId.value)) { "account gone" }
        val draft = DraftEntity(
            id = UUID.randomUUID().toString(),
            accountId = account.id,
            body = signatureBlock(account, alias = null),
            updatedAtMillis = System.currentTimeMillis(),
        )
        draftDao.upsert(draft)
        return checkNotNull(get(draft.id))
    }

    suspend fun createReply(messageId: MessageId, mode: ReplyMode): Draft {
        val original = checkNotNull(messageDao.get(messageId.value)) { "message gone" }
        val account = checkNotNull(accountDao.get(original.accountId)) { "account gone" }
        // Quoting needs the body; fetch it if this message was never opened.
        if (!messageDao.hasBody(original.id)) runCatching { mail.ensureBodies(ThreadId(original.threadId)) }
        val detail = mail.messageDetail(messageId)
        val originalText = detail?.body?.let { it.plainText?.takeIf(String::isNotBlank) ?: it.html?.let(HtmlSanitizer::toPlainText) }.orEmpty()
        val from = EmailAddress(original.fromAddress, original.fromName)
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(original.receivedAtMillis))
        val aliases = account.toModel().aliases
        // Mail sent to one of your aliases is answered from that alias, as Gmail does, with that alias's signature.
        // Following up on your own message goes out from the address you sent it from.
        val receivedAs = (listOf(from) + EmailAddress.parseList(original.toLine) + EmailAddress.parseList(original.ccLine))
            .firstNotNullOfOrNull { to -> aliases.firstOrNull { it.address.equals(to.address, ignoreCase = true) } }
        val signature = signatureBlock(account, receivedAs)

        val draft = when (mode) {
            ReplyMode.FORWARD -> DraftEntity(
                id = UUID.randomUUID().toString(),
                accountId = account.id,
                subject = ReplyBuilder.forwardSubject(original.subject),
                body = signature + ReplyBuilder.forwardBlock(originalText, from, date, original.subject, original.toLine),
                updatedAtMillis = System.currentTimeMillis(),
                fromAlias = receivedAs?.formatted(),
            )
            else -> {
                val recipients = ReplyBuilder.recipients(
                    ReplyBuilder.Original(
                        from = from,
                        replyTo = EmailAddress.parseList(original.replyToLine),
                        to = EmailAddress.parseList(original.toLine),
                        cc = EmailAddress.parseList(original.ccLine),
                    ),
                    myAddresses = setOf(account.email.lowercase()) + aliases.map { it.address.lowercase() },
                    replyAll = mode == ReplyMode.REPLY_ALL,
                )
                DraftEntity(
                    id = UUID.randomUUID().toString(),
                    accountId = account.id,
                    toLine = recipients.to.joinToString(", ") { it.formatted() },
                    ccLine = recipients.cc.joinToString(", ") { it.formatted() },
                    subject = ReplyBuilder.replySubject(original.subject),
                    body = signature + ReplyBuilder.quote(originalText, from, date),
                    inReplyToHeader = original.messageIdHeader,
                    referencesHeader = ReplyBuilder.references(original.referencesHeader, original.messageIdHeader).joinToString(" ").ifEmpty { null },
                    threadRemoteId = original.threadId.removePrefix("${original.accountId}|"),
                    updatedAtMillis = System.currentTimeMillis(),
                    fromAlias = receivedAs?.formatted(),
                )
            }
        }
        draftDao.upsert(draft)
        if (mode == ReplyMode.FORWARD) {
            detail?.attachments?.filterNot { it.isInline }?.forEach { a ->
                runCatching {
                    val source = mail.attachmentStream(a.id)
                    copyIntoDraft(draft.id, a.filename, a.mimeType) { out -> source.use { it.copyTo(out) } }
                }.onFailure { MailLog.w(TAG, "could not forward attachment", it) }
            }
        }
        return checkNotNull(get(draft.id))
    }

    /** What's in a draft as you write it. */
    data class Fields(
        val to: String = "",
        val cc: String = "",
        val bcc: String = "",
        val subject: String = "",
        val body: String = "",
        val fromAlias: EmailAddress? = null,
        /** The body with formatting, as HTML; null for a plain-text message. */
        val bodyHtml: String? = null,
        /** "Remind me if nobody replies by"; null for no reminder. */
        val followUpAtMillis: Long? = null,
    )

    suspend fun save(id: String, accountId: AccountId, fields: Fields) {
        val existing = draftDao.get(id)?.draft ?: return
        if (existing.status != DraftEntity.STATUS_DRAFT && existing.status != DraftEntity.STATUS_FAILED) return
        draftDao.upsert(
            (if (existing.accountId == accountId.value) existing else movedTo(existing, accountId.value)).copy(
                accountId = accountId.value, toLine = fields.to, ccLine = fields.cc, bccLine = fields.bcc,
                subject = fields.subject, body = fields.body, fromAlias = fields.fromAlias?.formatted(),
                bodyHtml = fields.bodyHtml, followUpAtMillis = fields.followUpAtMillis,
                updatedAtMillis = System.currentTimeMillis(),
            ),
        )
        forgetSealed(id)
        scheduleUpload(id)
    }

    /**
     * [draft] now to be sent from another account: its server copy and conversation belong to the old one, so the
     * copy is taken down there, and the conversation is looked up again in the new account.
     */
    private suspend fun movedTo(draft: DraftEntity, accountId: String): DraftEntity {
        draft.remoteId?.let { deleteRemoteLater(draft.accountId, it) }
        val thread = draft.inReplyToHeader?.let { messageDao.threadIdByHeader(accountId, it) }?.removePrefix("$accountId|")
        return draft.copy(remoteId = null, remoteVersion = null, uploadedAtMillis = 0, threadRemoteId = thread)
    }

    /** Copies the draft to the server shortly after the last edit, so it can be finished on another device. */
    internal fun scheduleUpload(id: String) {
        val request = OneTimeWorkRequestBuilder<DraftUploadWorker>()
            .setInitialDelay(UPLOAD_DELAY_SECONDS, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf(DraftUploadWorker.KEY_DRAFT_ID to id))
            .build()
        workManager.enqueueUniqueWork("draft-upload-$id", ExistingWorkPolicy.REPLACE, request)
    }

    suspend fun addAttachment(draftId: String, uri: Uri) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "attachment"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        copyIntoDraft(draftId, name, mime) { out ->
            checkNotNull(resolver.openInputStream(uri)) { "cannot open" }.use { it.copyTo(out) }
        }
    }

    /**
     * A picture to show in the text: made a sensible size for email (photos straight off a phone are several MB),
     * kept with the draft, and numbered. Returns the marker to put in the text where it goes, or null if the file
     * isn't a picture Android can read.
     */
    suspend fun addInlinePicture(draftId: String, uri: Uri): String? = withContext(Dispatchers.IO) {
        val bitmap = PictureShrinker.decode(context, uri) ?: return@withContext null
        val number = InlinePictures.nextNumber(draftDao.get(draftId)?.attachments.orEmpty().mapNotNull { it.contentId })
        val dir = draftDir(draftId).apply { mkdirs() }
        sealedFile(draftId).delete()
        val name = "picture-$number.jpg"
        val file = File(dir, "${System.nanoTime()}-$name")
        file.outputStream().use { PictureShrinker.writeJpeg(bitmap, it) }
        bitmap.recycle()
        draftDao.insertAttachment(
            DraftAttachmentEntity(
                draftId = draftId, filename = name, mimeType = "image/jpeg", path = file.absolutePath, sizeBytes = file.length(),
                contentId = InlinePictures.newContentId(number),
            ),
        )
        InlinePictures.marker(number)
    }

    suspend fun removeAttachment(attachmentId: Long, path: String) {
        draftDao.get(draftIdOf(path))?.let { forgetSealed(it.draft.id) }
        draftDao.deleteAttachment(attachmentId)
        withContext(Dispatchers.IO) { File(path).delete() }
    }

    /** Sent or discarded: the draft goes, and so does its copy on the server. */
    suspend fun delete(id: String) {
        val draft = draftDao.get(id)?.draft
        deleteLocal(id)
        draft?.remoteId?.let { deleteRemoteLater(draft.accountId, it) }
    }

    private fun deleteRemoteLater(accountId: String, remoteId: String) {
        val request = OneTimeWorkRequestBuilder<DraftRemoteDeleteWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf(DraftRemoteDeleteWorker.KEY_ACCOUNT_ID to accountId, DraftRemoteDeleteWorker.KEY_REMOTE_ID to remoteId))
            .build()
        workManager.enqueue(request)
    }

    internal suspend fun deleteLocal(id: String) {
        draftDao.delete(id)
        withContext(Dispatchers.IO) { draftDir(id).deleteRecursively() }
    }

    /** Replaces a draft's attachments with ones read from its server copy. */
    internal suspend fun replaceAttachments(draftId: String, attachments: List<io.github.gprot42.trupost.core.mime.ParsedAttachment>) {
        draftDao.deleteAttachments(draftId)
        withContext(Dispatchers.IO) { draftDir(draftId).deleteRecursively() }
        attachments.forEach { a -> copyIntoDraft(draftId, a.filename, a.mimeType) { it.write(a.bytes) } }
    }

    fun check(to: String, cc: String, bcc: String): SendCheck {
        val all = listOf(to, cc, bcc).flatMap { EmailAddress.parseList(it) }
        if (all.isEmpty()) return SendCheck.NoRecipients
        val bad = all.filterNot { EMAIL.matches(it.address) }.map { it.address }
        return if (bad.isEmpty()) SendCheck.Ok else SendCheck.InvalidAddresses(bad)
    }

    /**
     * Messages left at "Sending…" with nothing sending them any more, because the app was stopped part-way. They
     * may or may not have gone, so they are shown as not sent for you to decide, never sent again unasked.
     */
    internal suspend fun recoverInterrupted() {
        for (id in draftDao.idsWithStatus(DraftEntity.STATUS_SENDING)) {
            val active = workManager.getWorkInfosForUniqueWorkFlow(workName(id)).first().any { !it.state.isFinished }
            if (!active) draftDao.interrupted(id, SendWorker.ERROR_INTERRUPTED)
        }
    }

    /** Queues the draft; returns the undo window in seconds. */
    suspend fun send(id: String): Int {
        val delay = settings.current().undoSendSeconds
        val now = System.currentTimeMillis()
        if (draftDao.markQueued(id, now + delay * 1000L, now) == 0) return 0
        enqueueSend(id, delay.toLong())
        return delay
    }

    private fun enqueueSend(id: String, delaySeconds: Long) {
        val request = OneTimeWorkRequestBuilder<SendWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            // No network constraint (see SyncScheduler.syncNow); offline sends retry with backoff instead.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(workDataOf(SendWorker.KEY_DRAFT_ID to id))
            .addTag(SendWorker.TAG)
            .build()
        workManager.enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
    }

    /** Sends at [atMillis] instead of after the undo window ("send later"). */
    suspend fun schedule(id: String, atMillis: Long) {
        val now = System.currentTimeMillis()
        if (draftDao.markScheduled(id, atMillis, now) == 0) return
        enqueueSend(id, (atMillis - now).coerceAtLeast(0) / 1000)
    }

    /** Cancels a scheduled send; the message goes back to drafts. */
    suspend fun cancelSchedule(id: String): Boolean {
        if (draftDao.cancelScheduled(id) == 0) return false
        workManager.cancelUniqueWork(workName(id))
        return true
    }

    /** @return false if it is too late (already sending or sent). */
    suspend fun undoSend(id: String): Boolean {
        if (draftDao.cancelQueued(id) == 0) return false
        workManager.cancelUniqueWork(workName(id))
        return true
    }

    private suspend fun copyIntoDraft(draftId: String, filename: String, mime: String, write: (java.io.OutputStream) -> Unit) =
        withContext(Dispatchers.IO) {
            val dir = draftDir(draftId).apply { mkdirs() }
            sealedFile(draftId).delete()
            val file = File(dir, "${System.nanoTime()}-${MailRepository.safeFileName(filename)}")
            file.outputStream().use(write)
            draftDao.insertAttachment(DraftAttachmentEntity(draftId = draftId, filename = filename, mimeType = mime, path = file.absolutePath, sizeBytes = file.length()))
        }

    private fun draftDir(id: String) = File(context.filesDir, "outbox/$id")

    /**
     * The signature as it sits in a message body, for mail from [accountId] or from its send-as address [alias]:
     * the alias's own signature if it has one, otherwise the account's. Empty when there is none.
     */
    suspend fun signatureBlock(accountId: AccountId, alias: EmailAddress?): String =
        accountDao.get(accountId.value)?.let { signatureBlock(it, alias) }.orEmpty()

    private suspend fun signatureBlock(account: AccountEntity, alias: EmailAddress?): String {
        val own = alias?.let { settings.aliasSignatures.first()[it.address.lowercase()] }
        val signature = own ?: account.signature
        return if (signature.isBlank()) "" else "\n\n-- \n$signature"
    }

    /** Attachments live in the draft's own folder, so the path names the draft. */
    private fun draftIdOf(path: String): String = File(path).parentFile?.name.orEmpty()

    companion object {
        private const val TAG = "Drafts"
        private const val SEALED_PGP = "pgp"
        private const val SEALED_SMIME = "smime"
        private val EMAIL = Regex("""^[^@\s<>(),;:"]+@[^@\s<>(),;:"]+\.[^@\s<>(),;:"]+$""")
        fun workName(id: String) = "send-$id"
        private const val UPLOAD_DELAY_SECONDS = 8L
    }
}

@HiltWorker
class SendWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val draftDao: DraftDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
    private val drafts: DraftRepository,
    private val syncScheduler: SyncScheduler,
    private val followUps: FollowUps,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_DRAFT_ID) ?: return Result.failure()
        if (draftDao.markSending(id) == 0) {
            // Undone; or an earlier run was stopped while sending, and whether the message went is not known.
            draftDao.interrupted(id, ERROR_INTERRUPTED)
            return Result.success()
        }
        val row = draftDao.get(id) ?: return Result.success()
        val account = accountDao.get(row.draft.accountId)?.toModel()
            ?: return fail(id, ERROR_ACCOUNT)

        return try {
            val message = drafts.outgoing(row, account)
            engines.forAccount(account).send(account, message)
            afterSending(row.draft, message)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ReauthRequiredException) {
            accountDao.setNeedsReauth(account.id.value, true)
            fail(id, ERROR_SIGN_IN)
        } catch (e: PermanentFailureException) {
            MailLog.w(TAG, "send rejected", e)
            fail(id, ERROR_REJECTED)
        } catch (e: Exception) {
            MailLog.w(TAG, "send failed", e)
            if (runAttemptCount < MAX_ATTEMPTS) {
                draftDao.setStatus(id, DraftEntity.STATUS_QUEUED, null)
                Result.retry()
            } else {
                fail(id, ERROR_NETWORK)
            }
        }
    }

    /** It has gone: nothing that fails from here on may lead to sending it again. */
    private suspend fun afterSending(draft: DraftEntity, message: OutgoingMessage) = withContext(NonCancellable) {
        runCatching {
            val due = draft.followUpAtMillis
            val messageId = message.messageId
            if (due != null && messageId != null) followUps.sent(draft.accountId, messageId, message.subject, due)
        }.onFailure { MailLog.w(TAG, "couldn't set the reminder", it) }
        drafts.delete(draft.id)
        syncScheduler.syncNow()
    }

    private suspend fun fail(id: String, error: String): Result {
        draftDao.setStatus(id, DraftEntity.STATUS_FAILED, error)
        return Result.success()
    }

    companion object {
        const val KEY_DRAFT_ID = "draftId"
        const val TAG = "send"
        const val ERROR_SIGN_IN = "SIGN_IN"
        const val ERROR_REJECTED = "REJECTED"
        const val ERROR_NETWORK = "NETWORK"
        const val ERROR_ACCOUNT = "ACCOUNT"

        /** The app was stopped while sending; the message may have gone. */
        const val ERROR_INTERRUPTED = "INTERRUPTED"

        /** A reply to an encrypted conversation that couldn't be encrypted. */
        const val ERROR_NOT_ENCRYPTED = "NOT_ENCRYPTED"

        /** ~8 minutes of retries (15s, 30s, 1m, 2m, 4m) before showing "Couldn't send". */
        private const val MAX_ATTEMPTS = 6
    }
}
