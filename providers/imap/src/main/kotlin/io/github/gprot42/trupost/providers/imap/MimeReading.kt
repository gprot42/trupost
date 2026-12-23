package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.model.EmailAddress
import jakarta.mail.Address
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimePart
import jakarta.mail.internet.MimeUtility
import java.util.Date

/** Reading a message's headers, body and attachments: the same for IMAP and POP3. */
object MimeReading {
    /** The headers the app keeps about a message; [seen] and [flagged] come from the server where it has them. */
    fun headers(m: jakarta.mail.internet.MimeMessage, uid: Long, seen: Boolean, flagged: Boolean): ImapMessage {
        // An address the library can't read must not stop the whole mailbox: it is then taken as written.
        val from = runCatching { (m.from?.firstOrNull() as? InternetAddress)?.let { EmailAddress(it.address, it.personal) } }
            .getOrElse { EmailAddress.parseList(asWritten(m, "From")).firstOrNull() }
        return ImapMessage(
            uid = uid,
            messageId = m.messageID,
            inReplyTo = m.getHeader("In-Reply-To", null),
            references = m.getHeader("References", " "),
            from = from,
            to = runCatching { m.getRecipients(Message.RecipientType.TO).format() }.getOrElse { asWritten(m, "To") },
            cc = runCatching { m.getRecipients(Message.RecipientType.CC).format() }.getOrElse { asWritten(m, "Cc") },
            replyTo = m.getHeader("Reply-To", ",")?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) }.orEmpty(),
            subject = m.subject.orEmpty(),
            // POP3 only has the sender's own date, which can be wrong; mail can't have arrived in the future.
            receivedAt = (m.receivedDate ?: m.sentDate ?: Date()).time.coerceAtMost(System.currentTimeMillis()),
            seen = seen,
            flagged = flagged,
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

    private fun asWritten(m: jakarta.mail.internet.MimeMessage, header: String): String = runCatching {
        val raw = MimeUtility.unfold(m.getHeader(header, ",").orEmpty())
        runCatching { MimeUtility.decodeText(raw) }.getOrDefault(raw)
    }.getOrDefault("")

    /** The text, HTML, attachments and any meeting invitation in [message]. Attachments are named by part path. */
    @Suppress("CyclomaticComplexMethod") // one walk over the MIME tree, one branch per kind of part
    fun body(message: Part): ImapBody {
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
                isAttachment(part) -> attachments += attachment(part, path)
                part.isMimeType("text/html") && html == null -> html = part.content as? String
                part.isMimeType("text/plain") && plain == null -> plain = part.content as? String
            }
        }
        walk(message, "")
        return ImapBody(html, plain, attachments, calendar)
    }

    /** The bytes of the part at [partPath] ("2.1"), as [body] named it. */
    fun part(message: Part, partPath: String): ByteArray {
        var part = message
        for (segment in partPath.split('.').map { it.toInt() }) {
            while (part.isMimeType("message/rfc822")) part = part.content as Part
            part = if (part.isMimeType("multipart/*")) (part.content as Multipart).getBodyPart(segment - 1) else part
        }
        return part.inputStream.use { it.readBytes() }
    }

    private fun attachment(part: Part, path: String): ImapAttachment {
        val contentId = (part as? MimePart)?.contentID?.trim()?.removePrefix("<")?.removeSuffix(">")
        return ImapAttachment(
            partPath = path.ifEmpty { "1" },
            filename = part.fileName?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) } ?: "attachment",
            mimeType = part.contentType.substringBefore(';').trim().lowercase(),
            size = part.size.toLong().coerceAtLeast(0),
            contentId = contentId,
            isInline = contentId != null && !Part.ATTACHMENT.equals(part.disposition, ignoreCase = true),
        )
    }

    fun isAttachment(part: Part): Boolean =
        Part.ATTACHMENT.equals(part.disposition, ignoreCase = true) ||
            (!part.fileName.isNullOrBlank() && !part.isMimeType("text/plain") && !part.isMimeType("text/html")) ||
            (Part.INLINE.equals(part.disposition, ignoreCase = true) && !part.fileName.isNullOrBlank())

    private fun Array<Address>?.format(): String =
        this.orEmpty().joinToString(", ") { (it as? InternetAddress)?.toUnicodeString() ?: it.toString() }
}
