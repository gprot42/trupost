package io.github.gprot42.trupost.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RedactorTest {

    @Test
    fun `masks email addresses but keeps domain`() {
        assertEquals("from j***@example.com", Redactor.redact("from jane.doe@example.com"))
    }

    @Test
    fun `masks bearer tokens`() {
        val out = Redactor.redact("Authorization: Bearer ya29.a0AfH6SMBxyz-123")
        assertFalse(out.contains("ya29"))
    }

    @Test
    fun `masks key value secrets`() {
        val out = Redactor.redact("""{"refresh_token":"1//0gAbCdEf","expires_in":3599}""")
        assertFalse(out.contains("1//0gAbCdEf"))
        assert(out.contains("expires_in"))
    }

    @Test
    fun `masks imap xoauth2 payload`() {
        assertEquals(
            "A1 AUTHENTICATE XOAUTH2 [REDACTED]",
            Redactor.redact("A1 AUTHENTICATE XOAUTH2 dXNlcj1zb21ldXNlckBleGFtcGxlLmNvbQ=="),
        )
    }

    @Test
    fun `leaves ordinary text alone`() {
        assertEquals("synced 42 messages in 310ms", Redactor.redact("synced 42 messages in 310ms"))
    }
}
