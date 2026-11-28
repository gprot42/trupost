package io.github.gprot42.trupost.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkRedirectTest {
    private fun link(text: String, href: String) = """<p><a href="$href">$text</a></p>"""

    @Test
    fun `a calendar invitation's wrapped link is judged by where it ends up`() {
        val html = link(
            "https://us02web.zoom.us/j/87237669910",
            "https://www.google.com/url?q=https://us02web.zoom.us/j/87237669910&amp;sa=D&amp;source=calendar&amp;usg=AOvVaw0",
        )
        assertTrue(Safety.linkIssues(html).isEmpty())
    }

    @Test
    fun `an encoded destination is read too`() {
        val href = "https://www.google.com/url?sa=D&q=https%3A%2F%2Fus02web.zoom.us%2Fj%2F1"
        assertEquals("us02web.zoom.us", Safety.destinationHost(href))
        val outlook = "https://eur01.safelinks.protection.outlook.com/?url=https%3A%2F%2Fexample.org%2Fa&data=x"
        assertEquals("example.org", Safety.destinationHost(outlook))
    }

    @Test
    fun `a wrapper that hides a different site is still flagged, with the real destination`() {
        val wrapped = "https://www.google.com/url?q=https://evil.example/login&amp;sa=D"
        val html = link("https://us02web.zoom.us/j/1", wrapped)
        val issue = Safety.linkIssues(html).single()
        assertEquals("evil.example", issue.actualHost)
        assertEquals("says us02web.zoom.us but goes to evil.example", issue.reason)
    }

    @Test
    fun `other google pages and odd wrappers are left as they are`() {
        assertEquals("www.google.com", Safety.destinationHost("https://www.google.com/search?q=https://zoom.us"))
        assertEquals("www.google.com", Safety.destinationHost("https://www.google.com/url?q=javascript:alert(1)"))
        assertEquals("www.google.com", Safety.destinationHost("https://www.google.com/url"))
    }
}
