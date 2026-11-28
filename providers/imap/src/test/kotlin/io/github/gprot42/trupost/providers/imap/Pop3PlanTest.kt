package io.github.gprot42.trupost.providers.imap

import org.junit.Assert.assertEquals
import org.junit.Test

class Pop3PlanTest {
    private fun plan(
        removal: Pop3Removal,
        server: List<String>,
        phone: Set<String> = emptySet(),
        kept: Set<String> = emptySet(),
        trashed: Set<String> = emptySet(),
    ) = Pop3Plan.plan(server, phone, kept, trashed, removal, maxNew = 500)

    @Test
    fun `left on the server - headers for new mail, nothing removed, deleted elsewhere is gone here`() {
        val p = plan(Pop3Removal.KEEP, server = listOf("a", "b", "c"), phone = setOf("a", "x"), kept = setOf("k"))
        assertEquals(listOf("b", "c"), p.fetchHeaders)
        assertEquals(emptyList<String>(), p.fetchWhole)
        assertEquals(emptySet<String>(), p.removeFromServer)
        assertEquals(setOf("x"), p.gone)
    }

    @Test
    fun `removed once downloaded - new and older mail fetched whole, then everything kept leaves the server`() {
        val p =
            plan(Pop3Removal.AFTER_DOWNLOAD, server = listOf("a", "b", "k"), phone = setOf("a"), kept = setOf("k", "old"))
        assertEquals(emptyList<String>(), p.fetchHeaders)
        assertEquals(setOf("a", "b"), p.fetchWhole.toSet())
        assertEquals(setOf("a", "b", "k"), p.removeFromServer)
        // A kept message isn't on the server any more, and that's expected: it stays.
        assertEquals(emptySet<String>(), p.gone)
    }

    @Test
    fun `removed when deleted here - only trashed mail is fetched whole and removed`() {
        val p =
            plan(Pop3Removal.WHEN_DELETED, server = listOf("a", "b", "c", "k"), phone = setOf("a", "b"), kept = setOf("k"), trashed = setOf("b"))
        assertEquals(listOf("c"), p.fetchHeaders)
        assertEquals(listOf("b"), p.fetchWhole)
        assertEquals(setOf("b", "k"), p.removeFromServer)
    }

    @Test
    fun `a large first sync takes the newest`() {
        val p = Pop3Plan.plan((1..10).map { "$it" }, emptySet(), emptySet(), emptySet(), Pop3Removal.KEEP, maxNew = 3)
        assertEquals(listOf("8", "9", "10"), p.fetchHeaders)
    }
}
