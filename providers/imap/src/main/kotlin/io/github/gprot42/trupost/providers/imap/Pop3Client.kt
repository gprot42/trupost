package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.common.NetworkRoute
import jakarta.mail.FetchProfile
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.UIDFolder
import jakarta.mail.internet.MimeMessage
import org.eclipse.angus.mail.pop3.POP3Folder
import org.eclipse.angus.mail.pop3.POP3Store
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.Properties

/**
 * Thin, blocking POP3 client over Angus Mail. POP3 only knows the inbox, and names each message by a unique ID
 * (UIDL) that stays the same between sessions. Messages are only read, except by [delete], which the account's
 * "remove from the server" setting asks for. One instance = one session; always [close] it.
 */
class Pop3Client(private val config: ImapConfig, private val password: String) : Closeable {
    private val protocol = if (config.imapSecurity == Security.SSL_TLS) "pop3s" else "pop3"
    private val session: Session = Session.getInstance(properties())
    private val connection = lazy {
        (session.getStore(protocol) as POP3Store).also { it.connect(config.imapHost, config.imapPort, config.username, password) }
    }
    private val store: POP3Store by connection

    /** Logs in; throws AuthenticationFailedException on a bad password. */
    fun connect() {
        store.isConnected
    }

    /** Every message's unique ID, oldest first (POP3 numbers messages in arrival order). */
    fun uids(): List<String> = withInbox { f, messages -> messages.map { f.getUID(it) } }

    /**
     * Headers of the messages with [uids] (POP3 "TOP n 0", so bodies aren't downloaded), keyed by unique ID.
     * POP3 has no read or starred state; every message arrives unread.
     */
    fun headers(uids: Set<String>): Map<String, ImapMessage> = withInbox { f, messages ->
        messages.filter { f.getUID(it) in uids }.associate { m ->
            f.getUID(m) to MimeReading.headers(m as MimeMessage, uid = 0, seen = false, flagged = false)
        }
    }

    fun body(uid: String): ImapBody? = message(uid) { MimeReading.body(it) }

    fun part(uid: String, partPath: String): ByteArray? = message(uid) { MimeReading.part(it, partPath) }

    fun raw(uid: String): ByteArray? = message(uid) { m -> ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray() }

    /** Several whole messages in one go (one listing of the inbox), keyed by unique ID. */
    fun raws(uids: Set<String>): Map<String, ByteArray> = withInbox { f, messages ->
        messages.filter { f.getUID(it) in uids }.associate { m -> f.getUID(m) to ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray() }
    }

    /** Deletes the messages with [uids] from the server (they go when the session ends, as POP3 does it). */
    fun delete(uids: Set<String>): Int {
        if (uids.isEmpty()) return 0
        val folder = store.getFolder("INBOX") as POP3Folder
        folder.open(Folder.READ_WRITE)
        var marked = 0
        try {
            val messages = folder.messages
            folder.fetch(messages, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
            messages.filter { folder.getUID(it) in uids }.forEach {
                it.setFlag(Flags.Flag.DELETED, true)
                marked++
            }
        } finally {
            // Closing with expunge is what sends QUIT and makes the server delete them; a dropped connection deletes nothing.
            folder.close(true)
        }
        return marked
    }

    override fun close() {
        if (!connection.isInitialized()) return
        runCatching { if (store.isConnected) store.close() }
    }

    private fun <T> message(uid: String, read: (Message) -> T): T? = withInbox { f, messages ->
        messages.firstOrNull { f.getUID(it) == uid }?.let(read)
    }

    /** Opens the inbox read-only (nothing is ever marked for deletion) with every message's unique ID fetched. */
    private fun <T> withInbox(block: (POP3Folder, List<Message>) -> T): T {
        val folder = store.getFolder("INBOX") as POP3Folder
        folder.open(Folder.READ_ONLY)
        try {
            val messages = folder.messages
            folder.fetch(messages, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
            return block(folder, messages.toList())
        } finally {
            runCatching { folder.close(false) }
        }
    }

    private fun properties() = Properties().apply {
        put("mail.$protocol.connectiontimeout", "15000")
        put("mail.$protocol.timeout", "60000")
        if (config.imapSecurity == Security.STARTTLS) {
            put("mail.pop3.starttls.enable", "true")
            put("mail.pop3.starttls.required", "true")
        }
        if (config.imapSecurity != Security.NONE) put("mail.$protocol.ssl.checkserveridentity", "true")
        putAll(NetworkRoute.mailProperties(listOf(protocol)))
    }
}
