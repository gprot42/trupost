package io.github.gprot42.trupost.providers.gmail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GmailMimeParserTest {

    private fun b64(s: String, charset: java.nio.charset.Charset = Charsets.UTF_8) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(charset))

    private fun text(mime: String, body: String, contentType: String = "$mime; charset=UTF-8") = MessagePart(
        mimeType = mime,
        headers = listOf(MessageHeader("Content-Type", contentType)),
        body = MessagePartBody(size = body.length.toLong(), data = b64(body)),
    )

    @Test
    fun `picks html and plain from multipart alternative`() {
        val payload = MessagePart(
            mimeType = "multipart/alternative",
            parts = listOf(text("text/plain", "Hello"), text("text/html", "<p>Hello</p>")),
        )
        val parsed = GmailMimeParser.parse(payload)
        assertEquals("Hello", parsed.plainText)
        assertEquals("<p>Hello</p>", parsed.html)
        assertTrue(parsed.attachments.isEmpty())
    }

    @Test
    fun `finds attachments and inline images in nested mixed and related parts`() {
        val payload = MessagePart(
            mimeType = "multipart/mixed",
            parts = listOf(
                MessagePart(
                    mimeType = "multipart/related",
                    parts = listOf(
                        text("text/html", "<img src=\"cid:logo@x\">"),
                        MessagePart(
                            partId = "0.1", mimeType = "image/png", filename = "logo.png",
                            headers = listOf(MessageHeader("Content-ID", "<logo@x>"), MessageHeader("Content-Disposition", "inline")),
                            body = MessagePartBody(attachmentId = "ATT-LOGO", size = 100),
                        ),
                    ),
                ),
                MessagePart(
                    partId = "1", mimeType = "application/pdf", filename = "invoice.pdf",
                    headers = listOf(MessageHeader("Content-Disposition", "attachment; filename=invoice.pdf")),
                    body = MessagePartBody(attachmentId = "ATT-PDF", size = 2048),
                ),
            ),
        )
        val parsed = GmailMimeParser.parse(payload)
        assertEquals("<img src=\"cid:logo@x\">", parsed.html)
        assertNull(parsed.plainText)
        assertEquals(listOf("logo.png", "invoice.pdf"), parsed.attachments.map { it.filename })
        assertEquals("logo@x", parsed.attachments[0].contentId)
        assertTrue(parsed.attachments[0].isInline)
        assertEquals(false, parsed.attachments[1].isInline)
        assertEquals(2048L, parsed.attachments[1].size)
    }

    @Test
    fun `decodes declared charset`() {
        val latin = "Café – naïve".replace("–", "-")
        val part = MessagePart(
            mimeType = "text/plain",
            headers = listOf(MessageHeader("Content-Type", "text/plain; charset=\"ISO-8859-1\"")),
            body = MessagePartBody(data = b64(latin, Charsets.ISO_8859_1)),
        )
        assertEquals(latin, GmailMimeParser.parse(part).plainText)
    }

    @Test
    fun `unknown charset falls back to utf8`() {
        val part = text("text/plain", "héllo", contentType = "text/plain; charset=x-bogus")
        assertEquals("héllo", GmailMimeParser.parse(part).plainText)
    }

    @Test
    fun `single part html message`() {
        assertEquals("<b>x</b>", GmailMimeParser.parse(text("text/html", "<b>x</b>")).html)
    }
}
