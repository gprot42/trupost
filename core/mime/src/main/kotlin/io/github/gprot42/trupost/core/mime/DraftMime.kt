package io.github.gprot42.trupost.core.mime

import jakarta.mail.Address
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeUtility
import java.util.Properties

/** A draft read back from a server, where it may have been written in another mail app. */
data class ParsedDraft(
    val from: String?,
    val to: String,
    val cc: String,
    val bcc: String,
    val subject: String,
    val text: String?,
    val html: String?,
    val inReplyTo: String?,
    val references: String?,
    val dateMillis: Long?,
    val attachments: List<ParsedAttachment>,
)

class ParsedAttachment(val filename: String, val mimeType: String, val bytes: ByteArray)

object DraftMime {
    private val session: Session = Session.getInstance(Properties())

    /** Reads a raw RFC 822 draft. Unknown or broken parts are skipped; what can be read is kept. */
    fun parse(raw: ByteArray): ParsedDraft {
        val mime = MimeMessage(session, raw.inputStream())
        val found = Found()
        runCatching { walk(mime, found) }
        return ParsedDraft(
            from = runCatching { (mime.from?.firstOrNull() as? InternetAddress)?.address }.getOrNull(),
            to = recipients(mime, Message.RecipientType.TO),
            cc = recipients(mime, Message.RecipientType.CC),
            bcc = recipients(mime, Message.RecipientType.BCC),
            subject = runCatching { mime.subject }.getOrNull().orEmpty(),
            text = found.text,
            html = found.html,
            inReplyTo = mime.getHeader("In-Reply-To", null)?.trim()?.takeIf { it.isNotEmpty() },
            references = mime.getHeader("References", " ")?.trim()?.takeIf { it.isNotEmpty() },
            dateMillis = runCatching { mime.sentDate?.time }.getOrNull(),
            attachments = found.attachments,
        )
    }

    private class Found(var text: String? = null, var html: String? = null, val attachments: MutableList<ParsedAttachment> = mutableListOf())

    private fun walk(part: Part, found: Found) {
        val name = runCatching { part.fileName?.let(MimeUtility::decodeText) }.getOrNull()
        val attached = Part.ATTACHMENT.equals(part.disposition, ignoreCase = true) || name != null
        when {
            part.isMimeType("multipart/*") -> {
                val parts = part.content as Multipart
                for (i in 0 until parts.count) runCatching { walk(parts.getBodyPart(i), found) }
            }
            attached -> found.attachments += ParsedAttachment(
                filename = name ?: "attachment",
                mimeType = part.contentType.substringBefore(';').trim().lowercase(),
                bytes = part.inputStream.use { it.readBytes() },
            )
            part.isMimeType("text/plain") && found.text == null -> found.text = part.content as? String
            part.isMimeType("text/html") && found.html == null -> found.html = part.content as? String
        }
    }

    private fun recipients(mime: MimeMessage, type: Message.RecipientType): String =
        runCatching { mime.getRecipients(type) }.getOrNull().orEmpty().joinToString(", ", transform = ::format)

    private fun format(a: Address): String = (a as? InternetAddress)?.toUnicodeString() ?: a.toString()
}
