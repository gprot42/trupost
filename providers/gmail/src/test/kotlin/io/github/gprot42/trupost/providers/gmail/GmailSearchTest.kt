package io.github.gprot42.trupost.providers.gmail

import io.github.gprot42.trupost.core.model.SearchFilters
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class GmailSearchTest {
    @Test
    fun `words alone are passed through`() {
        assertEquals("quarterly report", gmailSearchQuery(" quarterly report ", SearchFilters()))
    }

    @Test
    fun `every filter becomes a Gmail operator`() {
        val filters = SearchFilters(
            from = "Alice Chen", hasAttachments = true, unread = true, starred = true, since = Instant.ofEpochSecond(1_700_000_000),
        )
        assertEquals(
            "invoice from:(Alice Chen) has:attachment is:unread is:starred after:1700000000",
            gmailSearchQuery("invoice", filters),
        )
    }

    @Test
    fun `filters work without words, and brackets can't break out of the sender`() {
        assertEquals("from:(bob  OR to: me) has:attachment", gmailSearchQuery("", SearchFilters(from = "bob) OR to:(me", hasAttachments = true)))
    }
}
