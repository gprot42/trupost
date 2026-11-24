package com.example.mail.core.mime

import com.example.mail.core.model.EmailAddress
import com.example.mail.core.model.OutgoingMessage
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import java.io.ByteArrayOutputStream
import java.io.File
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
                setHeader("Message-ID", "<${UUID.randomUUID()}@$domain>")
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

        if (message.attachments.isEmpty()) {
            mime.setText(message.body, "UTF-8", "plain")
        } else {
            val multipart = MimeMultipart("mixed")
            multipart.addBodyPart(MimeBodyPart().apply { setText(message.body, "UTF-8", "plain") })
            message.attachments.forEach { a ->
                multipart.addBodyPart(
                    MimeBodyPart().apply {
                        attachFile(File(a.path), a.mimeType, "base64")
                        fileName = a.filename
                    },
                )
            }
            mime.setContent(multipart)
        }
        mime.saveChanges()
        return ByteArrayOutputStream().also { mime.writeTo(it) }.toByteArray()
    }

    private fun EmailAddress.toInternet() = InternetAddress(address, name, "UTF-8")
}
