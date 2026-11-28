package io.github.gprot42.trupost.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SafeFileNameTest {
    @Test
    fun `path traversal is neutralised`() {
        assertEquals("_.._etc_passwd", MailRepository.safeFileName("/../etc/passwd"))
        assertEquals("_secret", MailRepository.safeFileName("..\\secret"))
    }

    @Test
    fun `hidden and empty names`() {
        assertEquals("bashrc", MailRepository.safeFileName(".bashrc"))
        assertEquals("attachment", MailRepository.safeFileName("  "))
    }

    @Test
    fun `normal names unchanged`() {
        assertEquals("Invoice 2026-11.pdf", MailRepository.safeFileName("Invoice 2026-11.pdf"))
    }
}
