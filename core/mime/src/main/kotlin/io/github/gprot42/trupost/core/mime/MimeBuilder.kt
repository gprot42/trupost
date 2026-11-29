package io.github.gprot42.trupost.core.mime

import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import jakarta.activation.DataHandler
import jakarta.mail.Message
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.Date
import java.util.Properties
import java.util.UUID

/** Builds RFC 5322 messages (UTF-8 headers, quoted-printable text, base64 attachments). */
object MimeBuilder {

    private val session: Session = Session.getInstance(Properties())

    fun build(message: OutgoingMessage, now: Date = Date()): ByteArray {
        val domain = message.from.address.substringAfter('@', "localhost")
        val mime = object : MimeMessage(session) {
            // Default implementation uses the device hostname, which leaks "localhost" or worse.
            override fun updateMessageID() {
                setHeader("Message-ID", message.messageId ?: "<${UUID.randomUUID()}@$domain>")
            }
        }
        mime.setFrom(message.from.toInternet())
        mime.setRecipients(Message.RecipientType.TO, message.to.map { it.toInternet() }.toTypedArray())
        if (message.cc.isNotEmpty()) mime.setRecipients(Message.RecipientType.CC, message.cc.map { it.toInternet() }.toTypedArray())
        if (message.bcc.isNotEmpty()) mime.setRecipients(Message.RecipientType.BCC, message.bcc.map { it.toInternet() }.toTypedArray())
        mime.setSubject(message.subject, "UTF-8")
        mime.sentDate = now
        message.inReplyTo?.let { mime.setHeader("In-Reply-To", it) }
        if (message.references.isNotEmpty()) mime.setHeader("References", message.references.joinToString(" "))

        // Already folded into short lines by whoever made it: the key is far longer than a header line may be.
        message.autocrypt?.let { mime.setHeader("Autocrypt", it) }
        val encrypted = message.pgpEncrypted
        val enveloped = message.smimeEncrypted
        when {
            encrypted != null -> mime.setContent(pgpMime(encrypted))
            enveloped != null -> {
                // S/MIME (RFC 8551): one part, the encrypted content in base64.
                val type = "application/pkcs7-mime; smime-type=enveloped-data; name=\"smime.p7m\""
                mime.dataHandler = DataHandler(ByteArrayDataSource(Base64.getDecoder().decode(enveloped), type))
                mime.setHeader("Content-Transfer-Encoding", "base64")
                mime.setHeader("Content-Disposition", "attachment; filename=\"smime.p7m\"")
            }
            else -> setContent(mime, message)
        }
        mime.saveChanges()
        return ByteArrayOutputStream().also { mime.writeTo(it) }.toByteArray()
    }

    /**
     * Only the content of [message] (text, formatting, attachments) as a MIME entity: its Content-* headers and
     * body, with no sender, recipients, subject or date. This is what gets encrypted for PGP/MIME.
     */
    fun buildContent(message: OutgoingMessage): ByteArray {
        val mime = MimeMessage(session)
        setContent(mime, message)
        mime.saveChanges()
        val keep = setOf("content-type", "content-transfer-encoding", "content-disposition", "mime-version")
        val drop = mime.allHeaders.toList().map { it.name }.filter { it.lowercase() !in keep }.distinct().toTypedArray()
        return ByteArrayOutputStream().also { mime.writeTo(it, drop) }.toByteArray()
    }

    private fun setContent(mime: MimeMessage, message: OutgoingMessage) {
        // Pictures shown in the text travel with the HTML; without HTML they are ordinary attachments.
        val inline = if (message.html != null) message.attachments.filter { it.contentId != null } else emptyList()
        val files = message.attachments - inline.toSet()
        val rich = alternative(message, inline)
        if (files.isEmpty()) {
            if (rich == null) mime.setText(message.body, "UTF-8", "plain") else mime.setContent(rich)
        } else {
            val multipart = MimeMultipart("mixed")
            multipart.addBodyPart(rich?.let { MimeBodyPart().apply { setContent(it) } } ?: plainPart(message))
            files.forEach { a ->
                multipart.addBodyPart(
                    MimeBodyPart().apply {
                        attachFile(File(a.path), a.mimeType, "base64")
                        fileName = a.filename
                    },
                )
            }
            mime.setContent(multipart)
        }
    }

    /** PGP/MIME (RFC 3156): a control part saying "Version: 1", then the armoured ciphertext. */
    private fun pgpMime(armored: String): MimeMultipart {
        val parts = MimeMultipart("encrypted; protocol=\"application/pgp-encrypted\"")
        parts.addBodyPart(
            MimeBodyPart().apply {
                dataHandler = DataHandler(ByteArrayDataSource("Version: 1\r\n".toByteArray(Charsets.US_ASCII), "application/pgp-encrypted"))
                setHeader("Content-Description", "PGP/MIME version identification")
            },
        )
        parts.addBodyPart(
            MimeBodyPart().apply {
                dataHandler = DataHandler(ByteArrayDataSource(armored.toByteArray(Charsets.US_ASCII), "application/octet-stream; name=\"encrypted.asc\""))
                setHeader("Content-Description", "OpenPGP encrypted message")
                setHeader("Content-Disposition", "inline; filename=\"encrypted.asc\"")
                setHeader("Content-Transfer-Encoding", "7bit")
            },
        )
        return parts
    }

    private fun inlinePart(picture: OutgoingAttachment) = MimeBodyPart().apply {
        attachFile(File(picture.path), picture.mimeType, "base64")
        fileName = picture.filename
        contentID = "<${picture.contentId}>"
        disposition = Part.INLINE
    }

    private fun plainPart(message: OutgoingMessage) = MimeBodyPart().apply { setText(message.body, "UTF-8", "plain") }

    /**
     * `multipart/alternative` when there is more than plain text: the plain text first, then the richer versions
     * (HTML, then a calendar reply), so every mail client can show something. Null for a plain-text message.
     */
    private fun alternative(message: OutgoingMessage, inline: List<OutgoingAttachment>): MimeMultipart? {
        if (message.html == null && message.calendarReply == null) return null
        val parts = MimeMultipart("alternative")
        parts.addBodyPart(plainPart(message))
        message.html?.let { html ->
            val htmlPart = MimeBodyPart().apply { setText(html, "UTF-8", "html") }
            if (inline.isEmpty()) {
                parts.addBodyPart(htmlPart)
            } else {
                // multipart/related (RFC 2387): the HTML first, then the pictures it shows by Content-ID.
                val related = MimeMultipart("related")
                related.addBodyPart(htmlPart)
                inline.forEach { picture -> related.addBodyPart(inlinePart(picture)) }
                parts.addBodyPart(MimeBodyPart().apply { setContent(related) })
            }
        }
        message.calendarReply?.let { ics ->
            // The method is repeated on the part, where calendars look first: an answer, or a proposed new time.
            val method = if ("\r\nMETHOD:COUNTER\r\n" in ics) "COUNTER" else "REPLY"
            val type = "text/calendar; charset=UTF-8; method=$method"
            val source = ByteArrayDataSource(ics.toByteArray(Charsets.UTF_8), type)
            parts.addBodyPart(MimeBodyPart().apply { dataHandler = DataHandler(source) })
        }
        return parts
    }

    private fun EmailAddress.toInternet() = InternetAddress(address, name, "UTF-8")
}
