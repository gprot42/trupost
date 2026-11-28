package io.github.gprot42.trupost.core.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackersTest {
    @Test
    fun `finds pixels by size, style, host and path`() {
        val html = """
            <img src="https://track.shop.test/open.gif?u=1" width="1" height="1">
            <img src="https://cdn.news.test/a.png" style="display:none">
            <img src="https://us1.list-manage.com/track/open.php?u=2">
            <img src="https://mail.example.test/wf/open?upn=3">
            <img src="https://cdn.news.test/header.png" width="600">
            <img src="https://cdn.news.test/photo.jpg">
            <img src="cid:logo">
        """
        val r = Trackers.scan(html)
        assertEquals(4, r.trackerCount)
        assertEquals(2, r.contentImages)
        assertEquals(listOf("track.shop.test", "cdn.news.test", "us1.list-manage.com", "mail.example.test"), r.trackerHosts)
    }

    @Test
    fun `ordinary images are not trackers`() {
        val r = Trackers.scan("""<img src="https://example.test/team.jpg" width="320" height="200"><img src="https://example.test/opening-hours.png">""")
        assertEquals(0, r.trackerCount)
        assertEquals(2, r.contentImages)
    }

    @Test
    fun `trackers are stripped even when images are allowed`() {
        val html = """<p>Hi</p><img src="https://t.shop.test/o.gif" width="1" height="1"><img src="https://cdn.shop.test/logo.png" width="120">"""
        val out = HtmlSanitizer.sanitizeHtml(html, allowRemoteContent = true)
        assertFalse(out.contains("o.gif"))
        assertTrue(out.contains("logo.png"))
    }
}
