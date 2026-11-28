package io.github.gprot42.trupost.core.mime

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant

class MboxTest {
    private fun mbox(vararg messages: String): String {
        val out = ByteArrayOutputStream()
        val box = Mbox(out)
        messages.forEach { box.add(it.toByteArray(), "alice@example.org", Instant.parse("2026-11-28T09:05:00Z")) }
        return out.toString(Charsets.UTF_8.name())
    }

    @Test
    fun `each message gets a From line and a blank line after it, with LF line ends`() {
        assertEquals(
            "From alice@example.org Sat Nov 28 09:05:00 2026\nSubject: Hi\n\nHello\n\n",
            mbox("Subject: Hi\r\n\r\nHello\r\n"),
        )
    }

    @Test
    fun `lines starting with From get one more quote mark, so they can be told apart and restored`() {
        val written = mbox("Subject: x\n\nFrom here on\n>From the top\nNot From here\n")
        assertEquals(
            "From alice@example.org Sat Nov 28 09:05:00 2026\nSubject: x\n\n>From here on\n>>From the top\nNot From here\n\n",
            written,
        )
    }

    @Test
    fun `two messages follow each other, and a message without a final line end gets one`() {
        val written = mbox("Subject: a\n\none", "Subject: b\n\ntwo\n")
        assertEquals(2, Regex("^From alice@example.org ", RegexOption.MULTILINE).findAll(written).count())
        assertEquals(true, written.contains("one\n\nFrom alice"))
    }
}
