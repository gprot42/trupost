package io.github.gprot42.trupost.core.safety

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkCleanerTest {
    private fun cleaned(url: String) = LinkCleaner.clean(url).url

    @Test
    fun `campaign and click tags are removed, the rest is kept in order and as written`() {
        val result = LinkCleaner.clean("https://shop.example/item?id=42&utm_source=newsletter&utm_medium=email&colour=dark%20blue&fbclid=AbC")
        assertEquals("https://shop.example/item?id=42&colour=dark%20blue", result.url)
        assertEquals(listOf("utm_source", "utm_medium", "fbclid"), result.removed)
    }

    @Test
    fun `personal identifiers from email platforms are removed`() {
        assertEquals("https://news.example/post", cleaned("https://news.example/post?mc_cid=123&mc_eid=abc"))
        assertEquals("https://blog.example/a", cleaned("https://blog.example/a?_hsenc=p2AN&_hsmi=99"))
        assertEquals("https://site.example/", cleaned("https://site.example/?mkt_tok=MDAx&_gl=1*abc"))
    }

    @Test
    fun `the fragment stays, and a link with nothing to remove is untouched`() {
        assertEquals("https://docs.example/page?lang=en#install", cleaned("https://docs.example/page?lang=en&gclid=x#install"))
        val plain = "https://docs.example/page?ref=footer&id=7#top"
        assertEquals(LinkCleaner.Cleaned(plain, emptyList()), LinkCleaner.clean(plain))
    }

    @Test
    fun `only web links are touched, and names match whatever their case`() {
        assertEquals("mailto:a@example.org?utm_source=x", cleaned("mailto:a@example.org?utm_source=x"))
        assertEquals("https://x.example/", cleaned("https://x.example/?UTM_Campaign=Spring"))
    }
}
