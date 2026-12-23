package io.github.gprot42.trupost.core.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerTest {

    private fun clean(html: String, remote: Boolean = false) = HtmlSanitizer.sanitizeHtml(html, remote)

    @Test
    fun `strips scripts and event handlers`() {
        val out = clean("""<p onclick="steal()">hi</p><script>alert(1)</script><img src="x" onerror="alert(2)">""")
        assertFalse(out.contains("<script"))
        assertFalse(out.contains("onclick"))
        assertFalse(out.contains("onerror"))
        assertFalse(out.contains("alert"))
        assertTrue(out.contains("hi"))
    }

    @Test
    fun `strips javascript and data links`() {
        val out = clean("""<a href="javascript:alert(1)">a</a><a href="data:text/html,x">b</a><a href="https://ok.example">c</a>""")
        assertFalse(out.contains("javascript:"))
        assertFalse(out.contains("data:text/html"))
        assertTrue(out.contains("href=\"https://ok.example\""))
    }

    @Test
    fun `strips iframes forms objects and meta refresh`() {
        val out = clean(
            """<iframe src="https://e.example"></iframe><form action="https://e.example"><input name=p></form>
               <object data="x"></object><meta http-equiv="refresh" content="0;url=https://e.example">""",
        )
        listOf("<iframe", "<form", "<input", "<object", "refresh").forEach { assertFalse(it, out.contains(it)) }
    }

    @Test
    fun `keeps layout markup used by real emails`() {
        val out = clean("""<table bgcolor="#fff" cellpadding="4"><tr><td style="color:red" colspan="2">x</td></tr></table>""")
        assertTrue(out.contains("bgcolor=\"#fff\""))
        assertTrue(out.contains("style=\"color:red\""))
        assertTrue(out.contains("colspan=\"2\""))
    }

    @Test
    fun `csp blocks remote loads unless allowed`() {
        val blocked = clean("<img src=\"https://t.example/p.gif\">")
        assertTrue(blocked.contains("img-src data: cid:;"))
        assertFalse(blocked.contains("img-src https:"))

        val allowed = clean("<img src=\"https://t.example/p.gif\">", remote = true)
        assertTrue(allowed.contains("img-src https:"))
        assertTrue(allowed.contains("default-src 'none'"))
    }

    @Test
    fun `links get noreferrer`() {
        assertTrue(clean("<a href=\"https://x.example\">x</a>").contains("noreferrer"))
    }

    @Test
    fun `detects remote content`() {
        assertTrue(HtmlSanitizer.hasRemoteContent("<img src=\"https://t.example/p.gif\">"))
        assertTrue(HtmlSanitizer.hasRemoteContent("<div style=\"background:url('http://t.example/a.png')\">"))
        assertFalse(HtmlSanitizer.hasRemoteContent("<img src=\"cid:logo\"><p>hi</p>"))
    }

    @Test
    fun `plain text is escaped`() {
        val out = HtmlSanitizer.plainTextToHtml("<script>x</script> & hi")
        assertFalse(out.contains("<script>"))
        assertTrue(out.contains("&lt;script&gt;"))
    }

    @Test
    fun `html to plain text keeps line breaks`() {
        val text = HtmlSanitizer.toPlainText("<p>Hi Anna,</p><p>See you<br>at 7.</p><script>x()</script><div>Bye</div>")
        assertEquals("Hi Anna,\nSee you\nat 7.\nBye", text)
    }

    @Test
    fun `dark pages flip colours and flip pictures back`() {
        val dark = HtmlSanitizer.sanitizeHtml("<p>Hello <img src=\"cid:a\"></p>", allowRemoteContent = false, dark = true)
        assertTrue(dark.contains("html{filter:invert(1) hue-rotate(180deg);}"))
        assertTrue(dark.contains("img,video,svg{filter:invert(1) hue-rotate(180deg);}"))
        val light = HtmlSanitizer.sanitizeHtml("<p>Hello</p>", allowRemoteContent = false)
        assertFalse(light.contains("invert("))
        assertTrue(HtmlSanitizer.plainTextToHtml("hi", dark = true).contains("invert(1)"))
    }

    @Test
    fun `odd picture references neither crash nor lose the picture`() {
        val images = mapOf("a+b@x" to "data:image/png;base64,AA", "c d@x" to "data:image/png;base64,BB")
        assertEquals("<img src=\"cid:%zz\">", HtmlSanitizer.withInlineImages("<img src=\"cid:%zz\">", images))
        assertTrue("AA" in HtmlSanitizer.withInlineImages("<img src=\"cid:a+b@x\">", images))
        assertTrue("BB" in HtmlSanitizer.withInlineImages("<img src=\"cid:c%20d@x\">", images))
    }
}
