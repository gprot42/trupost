package io.github.gprot42.trupost.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchQueryTest {
    @Test
    fun `words become quoted prefix terms`() = assertEquals("\"lisbon\"* \"flight\"*", SearchQuery.toFts("  lisbon   flight "))

    @Test
    fun `fts operators are stripped so input cannot break the query`() =
        assertEquals("\"OR\"* \"abc\"*", SearchQuery.toFts("\"OR\" (abc*) -"))

    @Test
    fun `a hyphenated word is looked for as the words it is stored as`() =
        assertEquals("\"follow\"* \"up\"*", SearchQuery.toFts("follow-up"))

    @Test
    fun `blank input gives no query`() = assertNull(SearchQuery.toFts("  \"\"  "))
}
