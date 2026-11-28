package io.github.gprot42.trupost.providers.imap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ImapPresetsTest {
    @Test
    fun `gmail addresses get the gmail servers`() {
        assertSame(ImapPresets.GMAIL, ImapPresets.forEmail("someone@gmail.com"))
        assertSame(ImapPresets.GMAIL, ImapPresets.forEmail("Someone@GoogleMail.com"))
        val config = ImapPresets.GMAIL.config("someone@gmail.com")
        assertEquals("imap.gmail.com", config.imapHost)
        assertEquals("smtp.gmail.com", config.smtpHost)
        assertEquals("someone@gmail.com", config.username)
        // Gmail files sent mail itself; a second copy would show every sent message twice.
        assertFalse(config.appendSentCopy)
    }

    @Test
    fun `other providers keep their own presets`() {
        assertSame(ImapPresets.YAHOO, ImapPresets.forEmail("a@yahoo.co.uk"))
        assertSame(ImapPresets.ICLOUD, ImapPresets.forEmail("a@me.com"))
        assertNull(ImapPresets.forEmail("a@example.org"))
        assertNull(ImapPresets.forEmail("not an address"))
    }
}
