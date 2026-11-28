package io.github.gprot42.trupost.core.mime

import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

class MimeBuilderTest {

    private fun parse(bytes: ByteArray) = MimeMessage(Session.getInstance(Properties()), bytes.inputStream())

    private val base = OutgoingMessage(
        from = EmailAddress("me@example.com", "Mé Myself"),
        to = listOf(EmailAddress("a@x.com", "Ånna")),
        cc = listOf(EmailAddress("c@x.com")),
        bcc = listOf(EmailAddress("hidden@x.com")),
        subject = "Café plans ☕",
        body = "Hello — see you at 7.\nLine two.",
        inReplyTo = "<orig@x.com>",
        references = listOf("<root@x.com>", "<orig@x.com>"),
    )

    @Test
    fun `round trips headers and unicode`() {
        val parsed = parse(MimeBuilder.build(base))
        assertEquals("Café plans ☕", parsed.subject)
        assertEquals("Ånna <a@x.com>", parsed.getHeader("To", ",").let { jakarta.mail.internet.MimeUtility.decodeText(it) })
        assertEquals("<orig@x.com>", parsed.getHeader("In-Reply-To", null))
        assertEquals("<root@x.com> <orig@x.com>", parsed.getHeader("References", null))
        assertEquals("Hello — see you at 7.\r\nLine two.", (parsed.content as String).trimEnd())
        assertTrue(parsed.getHeader("Message-ID", null).endsWith("@example.com>"))
    }

    @Test
    fun `raw bytes are ascii safe`() {
        val raw = String(MimeBuilder.build(base), Charsets.ISO_8859_1)
        assertTrue(raw.all { it.code < 128 })
        assertFalse(raw.contains("localhost"))
    }

    @Test
    fun `attachments become a mixed multipart`() {
        val file = File.createTempFile("att", ".txt").apply { writeText("packing list") ; deleteOnExit() }
        val msg = base.copy(attachments = listOf(OutgoingAttachment("Liste ü.txt", "text/plain", file.path)))
        val parsed = parse(MimeBuilder.build(msg))
        val mp = parsed.content as MimeMultipart
        assertEquals(2, mp.count)
        val part = mp.getBodyPart(1)
        assertEquals("Liste ü.txt", jakarta.mail.internet.MimeUtility.decodeText(part.fileName))
        assertEquals("packing list", part.inputStream.readBytes().toString(Charsets.UTF_8))
    }
}
