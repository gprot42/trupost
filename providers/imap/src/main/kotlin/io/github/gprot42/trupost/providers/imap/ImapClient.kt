package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.SearchFilters
import jakarta.mail.Address
import jakarta.mail.FetchProfile
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.UIDFolder
import jakarta.mail.event.MailEvent
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimePart
import jakarta.mail.internet.MimeUtility
import jakarta.mail.search.AndTerm
import jakarta.mail.search.BodyTerm
import jakarta.mail.search.ComparisonTerm
import jakarta.mail.search.FlagTerm
import jakarta.mail.search.FromStringTerm
import jakarta.mail.search.HeaderTerm
import jakarta.mail.search.OrTerm
import jakarta.mail.search.ReceivedDateTerm
import jakarta.mail.search.SearchTerm
import jakarta.mail.search.SubjectTerm
import org.eclipse.angus.mail.imap.IMAPFolder
import org.eclipse.angus.mail.imap.IMAPStore
import org.eclipse.angus.mail.imap.MessageVanishedEvent
import org.eclipse.angus.mail.imap.ResyncData
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.timerTask
import java.io.Closeable
import java.util.Date
import java.util.Properties
import io.github.gprot42.trupost.core.common.NetworkRoute

data class ImapMessage(
    val uid: Long,
    val messageId: String?,
    val inReplyTo: String?,
    val references: String?,
    val from: EmailAddress?,
    val to: String,
    val cc: String,
    val replyTo: String,
    val subject: String,
    val receivedAt: Long,
    val seen: Boolean,
    val flagged: Boolean,
    val hasAttachments: Boolean,
    val listUnsubscribe: String? = null,
    val listUnsubscribePost: String? = null,
    val authResults: String? = null,
    val autocrypt: String? = null,
    val readReceiptRequested: Boolean = false,
)

/** [highestModSeq] is null when the server has no CONDSTORE: then every sync has to compare flags in full. */
data class FolderStatus(val uidValidity: Long, val uidNext: Long, val highestModSeq: Long? = null)

/**
 * What changed in a folder since a MODSEQ: new flags for messages whose flags changed, and UIDs that are gone.
 * [vanished] only ever contains UIDs from the list of UIDs we asked about.
 */
data class FolderChanges(val flags: Map<Long, Pair<Boolean, Boolean>>, val vanished: Set<Long>)

data class FolderRoles(val inbox: String, val sent: String?, val trash: String?, val archive: String?, val spam: String?, val drafts: String? = null)

data class ImapAttachment(val partPath: String, val filename: String, val mimeType: String, val size: Long, val contentId: String?, val isInline: Boolean)

data class ImapBody(val html: String?, val plainText: String?, val attachments: List<ImapAttachment>, val calendar: String? = null)

/**
 * Thin, blocking IMAP/SMTP client over Angus Mail. One instance = one connection; always [close] it.
 * Contains no Android or database code, so it can be tested against a real server (GreenMail).
 */
class ImapClient(
    private val config: ImapConfig,
    private val password: String,
    /** Tests turn this off to exercise the plain-CONDSTORE path on a server that also has QRESYNC. */
    private val allowQresync: Boolean = true,
) : Closeable {

    private val session: Session = Session.getInstance(properties(config))
    private val connection = lazy {
        (session.getStore(if (config.imapSecurity == Security.SSL_TLS) "imaps" else "imap") as IMAPStore).also {
            it.connect(config.imapHost, config.imapPort, config.username, password)
        }
    }
    private val store: IMAPStore by connection

    /** Logs in; throws AuthenticationFailedException on a bad password. */
    fun connect() {
        store.isConnected
    }

    fun roles(): FolderRoles {
        val all = store.defaultFolder.list("*").filterIsInstance<IMAPFolder>()
        fun byAttr(attr: String) = all.firstOrNull { f -> f.attributes.any { it.equals(attr, ignoreCase = true) } }?.fullName
        fun byName(vararg names: String) = all.firstOrNull { f -> names.any { n -> f.fullName.equals(n, true) || f.name.equals(n, true) } }?.fullName
        return FolderRoles(
            inbox = "INBOX",
            sent = byAttr("\\Sent") ?: byName("Sent", "Sent Messages", "Sent Items", "Sent Mail", "INBOX.Sent"),
            trash = byAttr("\\Trash") ?: byName("Trash", "Deleted Messages", "Deleted Items", "Bin", "INBOX.Trash"),
            archive = byAttr("\\Archive") ?: byName("Archive", "Archives", "INBOX.Archive"),
            spam = byAttr("\\Junk") ?: byName("Junk", "Spam", "Bulk Mail", "INBOX.Junk"),
            drafts = byAttr("\\Drafts") ?: byName("Drafts", "Draft", "INBOX.Drafts"),
        )
    }

    /**
     * Every folder that can hold mail, by full name. Leaves out \\Noselect containers and the views some servers
     * (Gmail) list as folders: all mail, starred and important only repeat messages that live elsewhere.
     */
    fun folders(): List<String> = store.defaultFolder.list("*").filterIsInstance<IMAPFolder>()
        .filter { f -> (f.type and Folder.HOLDS_MESSAGES) != 0 && f.attributes.none { a -> NOT_FOLDERS.any { it.equals(a, ignoreCase = true) } } }
        .map { it.fullName }

    fun ensureFolder(name: String): String {
        val folder = store.getFolder(name)
        if (!folder.exists()) folder.create(Folder.HOLDS_MESSAGES)
        return folder.fullName
    }

    /** CONDSTORE (RFC 7162): the server numbers every change, so "nothing changed" costs one STATUS command. */
    val supportsCondstore: Boolean by lazy { store.hasCapability("CONDSTORE") || store.hasCapability("QRESYNC") }

    /** QRESYNC (RFC 7162): the server also lists the UIDs that were expunged, so we needn't check every UID. */
    val supportsQresync: Boolean by lazy { allowQresync && store.hasCapability("QRESYNC") }

    /** IDLE (RFC 2177): the server tells an open connection about new mail as it arrives. */
    val supportsIdle: Boolean by lazy { store.hasCapability("IDLE") }

    fun status(folder: String): FolderStatus {
        val f = store.getFolder(folder) as IMAPFolder
        val modSeq = if (supportsCondstore) runCatching { f.highestModSeq }.getOrNull()?.takeIf { it > 0 } else null
        return FolderStatus(f.uidValidity, f.uidNext, modSeq)
    }

    /**
     * Flag changes and deletions since [modSeq], for a server with CONDSTORE. With QRESYNC the server reports the
     * deleted UIDs itself; with plain CONDSTORE we ask which of [knownUids] still exist (UIDs only, no flags).
     */
    fun changesSince(folder: String, uidValidity: Long, modSeq: Long, knownUids: List<Long>): FolderChanges {
        val f = store.getFolder(folder) as IMAPFolder
        // Angus returns null rather than an empty list when the server reported nothing during SELECT.
        val events: List<MailEvent> = if (supportsQresync) {
            f.open(Folder.READ_ONLY, ResyncData(uidValidity, modSeq)).orEmpty()
        } else {
            f.open(Folder.READ_ONLY, ResyncData.CONDSTORE)
            emptyList()
        }
        try {
            val known = knownUids.toSet()
            val changed = f.getMessagesByUIDChangedSince(1, UIDFolder.LASTUID, modSeq)
            f.fetch(changed, FetchProfile().apply { add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            val flags = changed.associate { f.getUID(it) to (it.isSet(Flags.Flag.SEEN) to it.isSet(Flags.Flag.FLAGGED)) }
                .filterKeys { it in known }
            val vanished = if (supportsQresync) {
                events.filterIsInstance<MessageVanishedEvent>().flatMap { it.uiDs.toList() }.filter { it in known }.toSet()
            } else if (known.isEmpty()) {
                emptySet()
            } else {
                val present = f.getMessagesByUID(known.toLongArray()).filterNotNull().map { f.getUID(it) }.toSet()
                known - present
            }
            return FolderChanges(flags, vanished)
        } finally {
            runCatching { f.close(false) }
        }
    }

    private var idleFolder: IMAPFolder? = null

    /**
     * Waits on an open [folder] until the server reports something (new mail, a deletion, a flag change) or
     * [timeoutMs] passes. Returns false on timeout. Blocks; call [close] from another thread to stop it early.
     * Servers drop idle connections after 30 minutes, so keep [timeoutMs] well under that.
     */
    fun waitForChange(folder: String, timeoutMs: Long): Boolean {
        val f = idleFolder?.takeIf { it.isOpen && it.fullName == folder }
            ?: (store.getFolder(folder) as IMAPFolder).also { it.open(Folder.READ_ONLY); idleFolder = it }
        val timedOut = AtomicBoolean(false)
        val timer = Timer("imap-idle", true)
        // Any command on the folder from another thread ends IDLE; a NOOP does it harmlessly.
        timer.schedule(timerTask { timedOut.set(true); runCatching { f.doCommand { p -> p.simpleCommand("NOOP", null); null } } }, timeoutMs)
        try {
            f.idle(true)
        } finally {
            timer.cancel()
        }
        return !timedOut.get()
    }

    /** UIDs of messages received on or after [since]. */
    fun uidsSince(folder: String, since: Date): List<Long> = withFolder(folder, Folder.READ_ONLY) { f ->
        f.search(ReceivedDateTerm(ComparisonTerm.GE, since)).map { f.getUID(it) }
    }

    fun headers(folder: String, uids: List<Long>): List<ImapMessage> = withFolder(folder, Folder.READ_ONLY) { f ->
        if (uids.isEmpty()) return@withFolder emptyList()
        val messages = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
        fetchHeaders(f, messages)
        messages.map { toImapMessage(f, it as MimeMessage) }
    }

    /** New messages since [uidNext] (exclusive of anything older). */
    fun headersFrom(folder: String, uidNext: Long): List<ImapMessage> = withFolder(folder, Folder.READ_ONLY) { f ->
        // "uidNext:*" always returns at least the last message, even if older; filter it out.
        val messages = f.getMessagesByUID(uidNext, UIDFolder.LASTUID).filter { f.getUID(it) >= uidNext }.toTypedArray()
        fetchHeaders(f, messages)
        messages.map { toImapMessage(f, it as MimeMessage) }
    }

    /** Current flags for known UIDs. UIDs missing from the result were deleted or moved away. */
    fun flags(folder: String, uids: List<Long>): Map<Long, Pair<Boolean, Boolean>> = withFolder(folder, Folder.READ_ONLY) { f ->
        if (uids.isEmpty()) return@withFolder emptyMap()
        val messages = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
        f.fetch(messages, FetchProfile().apply { add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
        messages.associate { f.getUID(it) to (it.isSet(Flags.Flag.SEEN) to it.isSet(Flags.Flag.FLAGGED)) }
    }

    fun body(folder: String, uid: Long): ImapBody? = withFolder(folder, Folder.READ_ONLY) { f ->
        val message = f.getMessageByUID(uid) ?: return@withFolder null
        var html: String? = null
        var plain: String? = null
        val attachments = mutableListOf<ImapAttachment>()
        var calendar: String? = null
        fun walk(part: Part, path: String) {
            // A meeting invitation: an unnamed text/calendar part, an .ics file, or both. Small, so read it now.
            if (calendar == null && (part.isMimeType("text/calendar") || part.fileName?.endsWith(".ics", ignoreCase = true) == true)) {
                calendar = runCatching { part.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            }
            when {
                part.isMimeType("multipart/*") -> {
                    val mp = part.content as Multipart
                    for (i in 0 until mp.count) walk(mp.getBodyPart(i), if (path.isEmpty()) "${i + 1}" else "$path.${i + 1}")
                }
                part.isMimeType("message/rfc822") -> walk(part.content as Part, path)
                isAttachment(part) -> {
                    val contentId = (part as? MimePart)?.contentID?.trim()?.removePrefix("<")?.removeSuffix(">")
                    attachments += ImapAttachment(
                        partPath = path.ifEmpty { "1" },
                        filename = part.fileName?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) } ?: "attachment",
                        mimeType = part.contentType.substringBefore(';').trim().lowercase(),
                        size = part.size.toLong().coerceAtLeast(0),
                        contentId = contentId,
                        isInline = contentId != null && !Part.ATTACHMENT.equals(part.disposition, ignoreCase = true),
                    )
                }
                part.isMimeType("text/html") && html == null -> html = part.content as? String
                part.isMimeType("text/plain") && plain == null -> plain = part.content as? String
            }
        }
        walk(message, "")
        ImapBody(html, plain, attachments, calendar)
    }

    fun downloadPart(folder: String, uid: Long, partPath: String): ByteArray = withFolder(folder, Folder.READ_ONLY) { f ->
        var part: Part = checkNotNull(f.getMessageByUID(uid)) { "message gone" }
        for (segment in partPath.split('.').map { it.toInt() }) {
            while (part.isMimeType("message/rfc822")) part = part.content as Part
            part = if (part.isMimeType("multipart/*")) (part.content as Multipart).getBodyPart(segment - 1) else part
        }
        part.inputStream.use { it.readBytes() }
    }

    fun setFlag(folder: String, uids: List<Long>, flag: Flags.Flag, value: Boolean) = withFolder(folder, Folder.READ_WRITE) { f ->
        val messages = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
        if (messages.isNotEmpty()) f.setFlags(messages, Flags(flag), value)
    }

    /** Moves messages; returns old UID → new UID where the server reports it (UIDPLUS), else nothing. */
    fun move(from: String, uids: List<Long>, to: String): Map<Long, Long> = withFolder(from, Folder.READ_WRITE) { f ->
        val messages = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
        if (messages.isEmpty()) return@withFolder emptyMap()
        val oldUids = messages.map { f.getUID(it) }
        val dest = store.getFolder(to)
        val result = if (store.hasCapability("MOVE")) {
            f.moveUIDMessages(messages, dest)
        } else {
            // Copy, then delete the originals.
            f.copyUIDMessages(messages, dest).also {
                f.setFlags(messages, Flags(Flags.Flag.DELETED), true)
                f.expunge(messages)
            }
        }
        buildMap { result?.forEachIndexed { i, a -> if (a != null) put(oldUids[i], a.uid) } }
    }

    fun findByMessageId(folder: String, messageId: String): Long? = withFolder(folder, Folder.READ_ONLY) { f ->
        f.search(HeaderTerm("Message-ID", messageId)).firstOrNull()?.let { f.getUID(it) }
    }

    /**
     * Server-side search: the words in the subject, sender or body, narrowed by the filters IMAP can express
     * (it has none for attachments). Nothing to search for gives nothing.
     */
    fun search(folder: String, query: String, limit: Int, filters: SearchFilters = SearchFilters()): List<Long> {
        val terms = buildList<SearchTerm> {
            if (query.isNotBlank()) add(OrTerm(arrayOf(SubjectTerm(query), FromStringTerm(query), BodyTerm(query))))
            if (filters.from.isNotBlank()) add(FromStringTerm(filters.from.trim()))
            if (filters.unread) add(FlagTerm(Flags(Flags.Flag.SEEN), false))
            if (filters.starred) add(FlagTerm(Flags(Flags.Flag.FLAGGED), true))
            filters.since?.let { add(ReceivedDateTerm(ComparisonTerm.GE, Date.from(it))) }
        }
        if (terms.isEmpty()) return emptyList()
        val term = terms.singleOrNull() ?: AndTerm(terms.toTypedArray())
        return withFolder(folder, Folder.READ_ONLY) { f -> f.search(term).map { f.getUID(it) }.sortedDescending().take(limit) }
    }

    /**
     * Saves a message into [folder], optionally marked read (a sent copy) or as a draft. Returns its UID, or null if
     * the server won't say where it put it.
     */
    fun append(folder: String, raw: ByteArray, seen: Boolean, draft: Boolean = false): Long? {
        val f = store.getFolder(folder) as IMAPFolder
        val message = MimeMessage(session, raw.inputStream())
        if (seen) message.setFlag(Flags.Flag.SEEN, true)
        if (draft) message.setFlag(Flags.Flag.DRAFT, true)
        // UIDPLUS servers answer with the UID; for the rest, look the message up by its Message-ID.
        return f.appendUIDMessages(arrayOf(message))?.firstOrNull()?.uid
            ?: message.messageID?.let { findByMessageId(folder, it) }
    }

    /** UIDs of everything in [folder] that isn't marked deleted. */
    fun liveUids(folder: String): List<Long> = withFolder(folder, Folder.READ_ONLY) { f ->
        val messages = f.search(FlagTerm(Flags(Flags.Flag.DELETED), false))
        f.fetch(messages, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
        messages.map { f.getUID(it) }
    }

    /** One whole message as raw RFC 822 bytes, or null if it's gone. */
    fun raw(folder: String, uid: Long): ByteArray? = withFolder(folder, Folder.READ_ONLY) { f ->
        f.getMessageByUID(uid)?.let { m -> java.io.ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray() }
    }

    /** Deletes for good (drafts don't go through Trash). */
    fun delete(folder: String, uids: List<Long>) = withFolder(folder, Folder.READ_WRITE) { f ->
        val messages = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
        if (messages.isNotEmpty()) {
            f.setFlags(messages, Flags(Flags.Flag.DELETED), true)
            f.expunge(messages)
        }
    }

    /** Sends via SMTP. Recipients come from To/Cc/Bcc; the Bcc header is stripped on the wire. */
    fun send(raw: ByteArray) {
        val message = MimeMessage(session, raw.inputStream())
        val transport: Transport = session.getTransport(if (config.smtpSecurity == Security.SSL_TLS) "smtps" else "smtp")
        transport.connect(config.smtpHost, config.smtpPort, config.username, password)
        try {
            transport.sendMessage(message, message.allRecipients)
        } finally {
            transport.close()
        }
    }

    /** Checks SMTP credentials without sending anything. */
    fun verifySmtp() {
        val transport = session.getTransport(if (config.smtpSecurity == Security.SSL_TLS) "smtps" else "smtp")
        transport.connect(config.smtpHost, config.smtpPort, config.username, password)
        transport.close()
    }

    override fun close() {
        // Never connect just to close; may be called from another thread to end an IDLE wait.
        if (!connection.isInitialized()) return
        runCatching { idleFolder?.close(false) }
        runCatching { if (store.isConnected) store.close() }
    }

    private inline fun <T> withFolder(name: String, mode: Int, block: (IMAPFolder) -> T): T {
        val folder = store.getFolder(name) as IMAPFolder
        folder.open(mode)
        try {
            return block(folder)
        } finally {
            runCatching { folder.close(false) }
        }
    }

    private fun fetchHeaders(f: IMAPFolder, messages: Array<Message>) {
        f.fetch(
            messages,
            FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.FLAGS)
                add(FetchProfile.Item.CONTENT_INFO)
                add(UIDFolder.FetchProfileItem.UID)
                listOf(
                    "Message-ID", "In-Reply-To", "References", "Reply-To", "Cc", "List-Unsubscribe", "List-Unsubscribe-Post",
                    "Authentication-Results", "Disposition-Notification-To", "Return-Receipt-To", "Autocrypt",
                )
                    .forEach { add(it) }
            },
        )
    }

    private fun toImapMessage(f: IMAPFolder, m: MimeMessage): ImapMessage {
        val from = (m.from?.firstOrNull() as? InternetAddress)?.let { EmailAddress(it.address, it.personal) }
        return ImapMessage(
            uid = f.getUID(m),
            messageId = m.messageID,
            inReplyTo = m.getHeader("In-Reply-To", null),
            references = m.getHeader("References", " "),
            from = from,
            to = m.getRecipients(Message.RecipientType.TO).format(),
            cc = m.getRecipients(Message.RecipientType.CC).format(),
            replyTo = m.getHeader("Reply-To", ",")?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) }.orEmpty(),
            subject = m.subject.orEmpty(),
            receivedAt = (m.receivedDate ?: m.sentDate ?: Date()).time,
            seen = m.isSet(Flags.Flag.SEEN),
            flagged = m.isSet(Flags.Flag.FLAGGED),
            hasAttachments = m.isMimeType("multipart/mixed"),
            listUnsubscribe = m.getHeader("List-Unsubscribe", ",")?.let(MimeUtility::unfold),
            listUnsubscribePost = m.getHeader("List-Unsubscribe-Post", null),
            // Topmost header = added by your own provider; one per line, first line wins in core:safety.
            authResults = m.getHeader("Authentication-Results")?.joinToString("\n") { MimeUtility.unfold(it) },
            // More than one Autocrypt header means "ignore them all" by the standard.
            autocrypt = m.getHeader("Autocrypt")?.singleOrNull()?.let(MimeUtility::unfold),
            readReceiptRequested = m.getHeader("Disposition-Notification-To") != null || m.getHeader("Return-Receipt-To") != null,
        )
    }

    private fun Array<Address>?.format(): String = this.orEmpty().joinToString(", ") { (it as? InternetAddress)?.toUnicodeString() ?: it.toString() }

    private fun isAttachment(part: Part): Boolean =
        Part.ATTACHMENT.equals(part.disposition, ignoreCase = true) ||
            (!part.fileName.isNullOrBlank() && !part.isMimeType("text/plain") && !part.isMimeType("text/html")) ||
            (Part.INLINE.equals(part.disposition, ignoreCase = true) && !part.fileName.isNullOrBlank())

    private companion object {
        val NOT_FOLDERS = listOf("\\Noselect", "\\All", "\\Flagged", "\\Important")

        fun properties(c: ImapConfig) = Properties().apply {
            val imap = if (c.imapSecurity == Security.SSL_TLS) "imaps" else "imap"
            val smtp = if (c.smtpSecurity == Security.SSL_TLS) "smtps" else "smtp"
            put("mail.$imap.connectiontimeout", "15000")
            put("mail.$imap.timeout", "30000")
            put("mail.$imap.writetimeout", "30000")
            put("mail.$smtp.connectiontimeout", "15000")
            put("mail.$smtp.timeout", "30000")
            put("mail.$smtp.writetimeout", "30000")
            put("mail.$smtp.auth", "true")
            // Never let fetching a body (e.g. offline prefetch) mark a message read: use BODY.PEEK.
            put("mail.$imap.peek", "true")
            if (c.imapSecurity == Security.STARTTLS) {
                put("mail.imap.starttls.enable", "true")
                put("mail.imap.starttls.required", "true")
            }
            if (c.smtpSecurity == Security.STARTTLS) {
                put("mail.smtp.starttls.enable", "true")
                put("mail.smtp.starttls.required", "true")
            }
            if (c.imapSecurity != Security.NONE) put("mail.$imap.ssl.checkserveridentity", "true")
            if (c.smtpSecurity != Security.NONE) put("mail.$smtp.ssl.checkserveridentity", "true")
            // Through the proxy when one is set (Tor): the library asks it to CONNECT to the server by name.
            putAll(NetworkRoute.mailProperties(listOf(imap, smtp)))
        }
    }
}
