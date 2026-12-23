package io.github.gprot42.trupost.providers.imap

import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Properties

class MimeReadingTest {
    private fun read(vararg headers: String) = MimeReading.headers(
        MimeMessage(Session.getInstance(Properties()), (headers.joinToString("\r\n") + "\r\n\r\nHi").byteInputStream()), uid = 1, seen = false, flagged = false,
    )

    @Test
    fun `an address that can't be read doesn't stop the message`() {
        val m = read("From: Shop <news@@shop..test>", "To: undisclosed <<a@x.test>", "Cc: b@@x.test", "Subject: Sale")
        assertEquals("Sale", m.subject)
        assertTrue(m.to, "a@x.test" in m.to)
        assertTrue(m.cc, "b@@x.test" in m.cc)
    }

    @Test
    fun `mail dated in the future counts as arriving now`() {
        val m = read("From: a@x.test", "Date: Thu, 1 Jan 2099 10:00:00 +0000", "Subject: Early")
        assertTrue(m.receivedAt <= System.currentTimeMillis())
        assertEquals(1_767_261_600_000, read("From: a@x.test", "Date: Thu, 1 Jan 2026 10:00:00 +0000").receivedAt)
    }
}
