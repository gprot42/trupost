package io.github.gprot42.trupost.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalTextTest {
    @Test
    fun `a short message is shown whole, with server line ends made plain`() {
        val ready = OriginalText.ready("Subject: Hi\r\nFrom: a@example.com\r\n\r\nHello".toByteArray())
        assertFalse(ready.cut)
        assertEquals("Subject: Hi\nFrom: a@example.com\n\nHello", ready.pieces.joinToString("\n"))
    }

    @Test
    fun `a long message is shown in pieces that join back to the same text`() {
        val text = (1..95).joinToString("\n") { "Line $it" }
        val ready = OriginalText.ready(text.toByteArray())
        assertEquals(3, ready.pieces.size)
        assertEquals(text, ready.pieces.joinToString("\n"))
    }

    @Test
    fun `a very large message is cut for showing but kept whole for saving`() {
        val bytes = ByteArray(OriginalText.MAX_SHOWN + 500) { 'a'.code.toByte() }
        val ready = OriginalText.ready(bytes)
        assertTrue(ready.cut)
        assertEquals(OriginalText.MAX_SHOWN, ready.pieces.sumOf { it.length })
        assertEquals(bytes.size, ready.bytes.size)
    }

    @Test
    fun `the file is named after the subject, without characters a file system refuses`() {
        assertEquals("Re Dinner on Friday.eml", OriginalText.fileName("Re: Dinner on Friday?"))
        assertEquals("a b.eml", OriginalText.fileName("a/b"))
        assertEquals("message.eml", OriginalText.fileName(" ?? "))
        assertEquals(64, OriginalText.fileName("x".repeat(200)).length)
    }
}
