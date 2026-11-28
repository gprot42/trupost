package io.github.gprot42.trupost.core.html

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrintDocumentTest {
    private val labels = HtmlSanitizer.PrintLabels("From", "To", "Cc", "Date")

    @Test
    fun `headers are escaped, bodies are cleaned, nothing remote can load`() {
        val doc = HtmlSanitizer.printDocument(
            subject = "Plans <b>",
            parts = listOf(
                HtmlSanitizer.PrintPart(
                    "Sam <sam@x.test>", "me@x.test", "", "Nov 25",
                    html = "<p>Hi</p><script>alert(1)</script><img src=\"https://t.test/p.gif\">",
                    plainText = null,
                ),
                HtmlSanitizer.PrintPart("me@x.test", "Sam <sam@x.test>", "", "Nov 26", null, "Plain <reply>"),
            ),
            labels = labels,
        )
        assertTrue(doc.contains("Plans &lt;b&gt;"))
        assertTrue(doc.contains("Sam &lt;sam@x.test&gt;"))
        assertTrue(doc.contains("<p>Hi</p>"))
        assertTrue(doc.contains("Plain &lt;reply&gt;"))
        assertFalse(doc.contains("<script"))
        assertTrue(doc.contains("default-src 'none'; img-src data: cid:"))
        // Empty Cc is left out.
        assertFalse(doc.contains("<th>Cc</th>"))
    }
}
