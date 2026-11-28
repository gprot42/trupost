package io.github.gprot42.trupost.core.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeHtmlTest {
    private val quoted = listOf("> Lunch at noon?", "> Bring <Kim>.")
    private val reply = "<p>Yes!</p><p>On Nov 25, Sam wrote:</p><p>&gt; Lunch at noon?</p><p>&gt; Bring &lt;Kim&gt;.</p>"
    private val original = ComposeHtml.Original("<p>Lunch at <b>noon</b>?</p><script>x()</script>", quoted)

    @Test
    fun `plain text becomes escaped paragraphs and is not formatting`() {
        val html = ComposeHtml.fromPlain("a < b\n\nnext")
        assertEquals("<p>a &lt; b</p><p><br></p><p>next</p>", html)
        assertFalse(ComposeHtml.hasFormatting(html))
        assertTrue(ComposeHtml.hasFormatting("<p>some <b>bold</b></p>"))
        assertTrue(ComposeHtml.hasFormatting("<ul><li>item</li></ul>"))
    }

    @Test
    fun `a plain message with no formatted original needs no HTML part`() {
        assertNull(ComposeHtml.forSending("<p>Hello</p>", "Hello", null))
        assertNull(ComposeHtml.forSending(null, "Hello", null))
        assertNull(ComposeHtml.forSending(reply, "", ComposeHtml.Original(html = null, quotedLines = quoted)))
    }

    @Test
    fun `an untouched quote shows the original's own formatting, cleaned`() {
        val html = ComposeHtml.forSending(reply, "", original)!!
        assertTrue(html.contains("<div>Yes!</div>"))
        assertTrue(html.contains("<blockquote"))
        assertTrue(html.contains("Lunch at <b>noon</b>?"))
        assertFalse(html.contains("script"))
        assertFalse(html.contains("&gt; Lunch"))
    }

    @Test
    fun `a trimmed quote sends only the lines that were kept, never the full original`() {
        val trimmed = "<p><b>Yes</b></p><p>On Nov 25, Sam wrote:</p><p>&gt; Lunch at noon?</p>"
        val html = ComposeHtml.forSending(trimmed, "", original)!!
        assertTrue(html.contains("<div>Lunch at noon?</div>"))
        assertFalse(html.contains("Kim"))
        assertFalse(html.contains("<b>noon</b>"))
    }

    @Test
    fun `typing between quoted lines leaves the text as written`() {
        val inline = "<p><i>See below</i></p><p>On Nov 25, Sam wrote:</p><p>&gt; Lunch at noon?</p><p>Yes</p><p>&gt; Bring &lt;Kim&gt;.</p>"
        val html = ComposeHtml.forSending(inline, "", original)!!
        assertFalse(html.contains("<blockquote"))
        assertTrue(html.contains("&gt; Lunch at noon?"))
    }

    @Test
    fun `lines go out as blocks without paragraph gaps, blank lines kept`() {
        val html = ComposeHtml.forSending("<p><b>Hi</b></p><br><p>Bye</p>", "", null)!!
        assertTrue(html.contains("<div><b>Hi</b></div><div><br></div><div>Bye</div>"))
    }

    @Test
    fun `a lone space between styled words survives loading into the editor`() {
        assertEquals("<p><b>a</b><i> b</i> c</p>", ComposeHtml.forEditor("<p><b>a</b> <i>b</i> c</p>"))
        assertEquals("<p>x</p><p>y</p>", ComposeHtml.forEditor("<p>x</p> <p>y</p>").replace(" ", ""))
    }

    @Test
    fun `a draft from another app keeps its formatting unless it quotes a message`() {
        assertEquals("<p><b>Hi</b></p><p>there</p>", ComposeHtml.fromForeign("<div><b>Hi</b></div><div>there</div><script>x()</script>"))
        assertNull(ComposeHtml.fromForeign("<div>Hi</div><div>there</div>"))
        assertNull(ComposeHtml.fromForeign("<div><b>Hi</b></div><blockquote>old</blockquote>"))
    }

    @Test
    fun `anything the editor can't produce is dropped`() {
        val html = ComposeHtml.forSending("<p><b>Hi</b><img src=x onerror=y()><script>z()</script></p>", "", null)!!
        assertFalse(html.contains("img"))
        assertFalse(html.contains("script"))
        assertTrue(html.contains("<b>Hi</b>"))
    }
}
