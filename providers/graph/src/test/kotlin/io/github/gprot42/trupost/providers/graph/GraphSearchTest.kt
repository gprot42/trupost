package io.github.gprot42.trupost.providers.graph

import io.github.gprot42.trupost.core.model.SearchFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GraphSearchTest {
    @Test
    fun `words are quoted as one search string`() {
        assertEquals("\"budget 2026\"", graphSearchQuery("budget \"2026\"", SearchFilters()))
    }

    @Test
    fun `sender and attachments become KQL properties`() {
        assertEquals(
            "\"budget from:alice from:chen hasAttachments:true\"",
            graphSearchQuery("budget", SearchFilters(from = "Alice: Chen".lowercase(), hasAttachments = true)),
        )
    }

    @Test
    fun `filters the server can't apply leave nothing to ask`() {
        assertNull(graphSearchQuery(" ", SearchFilters(unread = true, starred = true)))
    }
}
