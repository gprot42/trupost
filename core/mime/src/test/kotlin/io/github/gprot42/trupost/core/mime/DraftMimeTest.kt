package io.github.gprot42.trupost.core.mime

import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class DraftMimeTest {
    private val me = EmailAddress("me@x.test", "Me")

    @Test
    fun `a draft this app uploaded reads back the same`() {
        val file = File.createTempFile("notes", ".txt").apply { writeText("route notes"); deleteOnExit() }
        val raw = MimeBuilder.build(
            OutgoingMessage(
                from = me, to = listOf(EmailAddress("sam@x.test", "Sam Okafor")), cc = listOf(EmailAddress("kim@x.test")),
                bcc = listOf(EmailAddress("boss@x.test")), subject = "Plän", body = "Hello\n> quoted", html = "<div><b>Hello</b></div>",
                inReplyTo = "<a@x.test>", references = listOf("<r@x.test>", "<a@x.test>"),
                attachments = listOf(OutgoingAttachment("nötes.txt", "text/plain", file.path)),
            ),
        )
        val d = DraftMime.parse(raw)
        assertEquals("me@x.test", d.from)
        assertEquals("Sam Okafor <sam@x.test>", d.to)
        assertEquals("kim@x.test", d.cc)
        assertEquals("boss@x.test", d.bcc)
        assertEquals("Plän", d.subject)
        assertEquals("Hello\n> quoted", d.text?.replace("\r\n", "\n")?.trimEnd())
        assertEquals("<div><b>Hello</b></div>", d.html?.trim())
        assertEquals("<a@x.test>", d.inReplyTo)
        assertEquals("<r@x.test> <a@x.test>", d.references)
        assertEquals(listOf("nötes.txt"), d.attachments.map { it.filename })
        assertEquals("route notes", d.attachments.single().bytes.decodeToString())
    }

    @Test
    fun `an empty draft from elsewhere has no recipients or text`() {
        val d = DraftMime.parse("Subject: later\r\n\r\n".toByteArray())
        assertEquals("", d.to)
        assertEquals("later", d.subject)
        assertEquals("", d.text.orEmpty().trim())
        assertNull(d.html)
        assertEquals(emptyList<String>(), d.attachments.map { it.filename })
    }
}
