package io.github.gprot42.trupost.core.mime

import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PgpMimeTest {
    private val me = EmailAddress("me@example.org", "Me")
    private val message = OutgoingMessage(
        from = me, to = listOf(EmailAddress("you@example.org", null)), subject = "Secret plans",
        body = "the plain text", html = "<p>the <b>formatted</b> text</p>",
    )

    @Test
    fun `the content alone has no envelope headers and parses back`() {
        val content = MimeBuilder.buildContent(message).toString(Charsets.UTF_8)
        val headers = content.substringBefore("\r\n\r\n")
        assertTrue(headers.contains("Content-Type: multipart/alternative"))
        listOf("From:", "To:", "Subject:", "Date:", "Message-ID:").forEach { assertFalse("$it leaked", headers.contains(it)) }
        val parsed = DraftMime.parse(content.toByteArray())
        assertEquals("the plain text", parsed.text?.trim())
        assertTrue(parsed.html.orEmpty().contains("<b>formatted</b>"))
    }

    @Test
    fun `an encrypted message goes out as pgp mime without the readable content`() {
        val armored = "-----BEGIN PGP MESSAGE-----\n\nabcdef\n-----END PGP MESSAGE-----\n"
        val raw = MimeBuilder.build(message.copy(pgpEncrypted = armored)).toString(Charsets.UTF_8)
        assertTrue(raw.contains("multipart/encrypted"))
        assertTrue(raw.contains("protocol=\"application/pgp-encrypted\""))
        assertTrue(raw.contains("Version: 1"))
        assertTrue(raw.contains("-----BEGIN PGP MESSAGE-----"))
        assertTrue(raw.contains("Subject: Secret plans"))
        assertFalse(raw.contains("the plain text"))
        assertFalse(raw.contains("formatted"))
    }
}
