package io.github.gprot42.trupost.core.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InlinePicturesTest {
    @Test
    fun `numbers come from the content ID and carry on after the highest`() {
        val one = InlinePictures.newContentId(1)
        val three = InlinePictures.newContentId(3)
        assertEquals(1, InlinePictures.number(one))
        assertEquals("[Picture 3]", InlinePictures.markerFor(three))
        assertEquals(4, InlinePictures.nextNumber(listOf(one, three)))
        assertEquals(1, InlinePictures.nextNumber(emptyList()))
        assertTrue(one.endsWith("@trupost"))
    }

    @Test
    fun `markers become pictures, and a deleted marker leaves its picture unplaced`() {
        val one = InlinePictures.newContentId(1)
        val two = InlinePictures.newContentId(2)
        val (html, placed) = InlinePictures.place("<div>Look: [Picture 1] nice</div>", listOf(one, two))
        assertTrue(html.contains("""<img src="cid:$one" alt="Picture 1" style="max-width:100%;height:auto">"""))
        assertFalse(html.contains("[Picture 1]"))
        assertEquals(setOf(one), placed)
    }

    @Test
    fun `picture 1 doesn't match inside picture 10`() {
        val ten = InlinePictures.newContentId(10)
        val one = InlinePictures.newContentId(1)
        val (html, placed) = InlinePictures.place("<div>[Picture 10]</div>", listOf(one, ten))
        assertEquals(setOf(ten), placed)
        assertTrue(html.contains("cid:$ten"))
    }

    @Test
    fun `the reader swaps cid pictures for their data, and leaves unknown ones alone`() {
        val page = HtmlSanitizer.sanitizeHtml("""<p>A <img src="cid:one@x"> B <img src="cid:two@x"></p>""", allowRemoteContent = false)
        val shown = HtmlSanitizer.withInlineImages(page, mapOf("one@x" to "data:image/png;base64,AAAA"))
        assertTrue(shown.contains("""src="data:image/png;base64,AAAA""""))
        assertTrue(shown.contains("cid:two@x"))
    }
}
