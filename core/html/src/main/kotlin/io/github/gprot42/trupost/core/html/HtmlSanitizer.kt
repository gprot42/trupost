package io.github.gprot42.trupost.core.html

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

/**
 * Turns untrusted email HTML into a self-contained document that is safe to show in a WebView.
 *
 * Defence in depth — each layer would stop most attacks on its own:
 * 1. Allow-list sanitising (no script, iframe, form, object, event handlers, javascript: URLs).
 * 2. A Content-Security-Policy that forbids scripts and, unless the user opts in, all remote loads.
 * 3. The WebView itself runs with JavaScript, file and content access disabled.
 */
object HtmlSanitizer {

    private val safelist: Safelist = Safelist.relaxed()
        .addTags("center", "font", "hr", "s", "del", "ins", "abbr", "address", "big", "tt", "mark")
        .addAttributes(
            ":all",
            "style", "class", "align", "valign", "dir", "lang", "title", "width", "height", "bgcolor", "color",
        )
        .addAttributes("table", "border", "cellpadding", "cellspacing", "summary")
        .addAttributes("td", "colspan", "rowspan", "nowrap", "background")
        .addAttributes("th", "colspan", "rowspan", "nowrap", "scope")
        .addAttributes("font", "face", "size")
        .addAttributes("img", "border", "hspace", "vspace")
        .addProtocols("img", "src", "cid", "data")
        .addProtocols("a", "href", "tel")
        .removeProtocols("a", "href", "ftp")
        .preserveRelativeLinks(false)

    private const val PRINT_CSS = """
        .print-subject{font-size:20px;margin:0 0 16px}
        .print-message{border-top:1px solid #ccc;padding-top:12px;margin-top:16px;break-inside:auto}
        .print-headers{font-size:12px;color:#333;margin-bottom:8px;border-collapse:collapse}
        .print-headers th{text-align:left;padding:0 12px 2px 0;font-weight:600;vertical-align:top}
        .print-headers td{padding:0 0 2px}
        .print-body img{max-width:100%;height:auto}
    """

    /**
     * Light-on-dark without scripts: flip every colour, then turn hues back so blue stays blue, and flip pictures
     * a second time so they look as sent. The page itself has no background, so the app's own dark colour shows
     * through behind the text; a message that paints its own white panels gets black ones.
     */
    private const val DARK_CSS = """
        html{filter:invert(1) hue-rotate(180deg);}
        img,video,svg{filter:invert(1) hue-rotate(180deg);}
    """

    private const val BASE_CSS = """
        html,body{margin:0;padding:0;}
        body{padding:4px 12px 12px;font-family:sans-serif;font-size:15px;line-height:1.45;overflow-wrap:anywhere;word-break:break-word;}
        img{max-width:100% !important;height:auto;}
        table{max-width:100% !important;}
        pre{white-space:pre-wrap;font-family:inherit;font-size:inherit;margin:0;}
        blockquote{margin:0 0 0 8px;padding-left:8px;border-left:2px solid #ccc;}
    """

    /** True if rendering with remote content allowed would fetch anything from the network. */
    fun hasRemoteContent(html: String): Boolean = Jsoup.parse(html).allElements.any { el ->
        remoteUrl.containsMatchIn(el.attr("src")) ||
            remoteUrl.containsMatchIn(el.attr("background")) ||
            remoteCssUrl.containsMatchIn(el.attr("style"))
    }

    private val remoteUrl = Regex("""^\s*https?:""", RegexOption.IGNORE_CASE)
    private val remoteCssUrl = Regex("""url\(\s*['"]?\s*https?:""", RegexOption.IGNORE_CASE)

    /**
     * [document] (already sanitised) with each `cid:` picture replaced by its data from [images] (Content-ID →
     * `data:` URI), so pictures sent inside a message show where they belong.
     */
    fun withInlineImages(document: String, images: Map<String, String>): String {
        if (images.isEmpty() || "cid:" !in document) return document
        return CID_SRC.replace(document) { m ->
            // A plus sign is an ordinary character in a Content-ID, and a badly written one must not stop the message opening.
            val written = m.groupValues[2]
            val id = runCatching { java.net.URLDecoder.decode(written.replace("+", "%2B"), "UTF-8") }.getOrDefault(written)
            images[id]?.let { "src=${m.groupValues[1]}$it${m.groupValues[1]}" } ?: m.value
        }
    }

    private val CID_SRC = Regex("""src=(["'])cid:([^"']+)\1""", RegexOption.IGNORE_CASE)

    fun sanitizeHtml(html: String, allowRemoteContent: Boolean, dark: Boolean = false): String {
        val clean = Cleaner(safelist).clean(Jsoup.parse(html))
        // Tracking pixels go, always: loading images must never mean "tell the sender I opened this".
        clean.select("img[src]").filter(Trackers::isTracker).forEach { it.remove() }
        clean.select("a[href]").forEach { it.attr("rel", "noopener noreferrer nofollow") }
        return wrap(clean, allowRemoteContent, if (dark) DARK_CSS else "")
    }

    /** Cleaned HTML without the page wrapper, for placing inside another document (a quoted original). */
    fun sanitizeFragment(html: String): String {
        val clean = Cleaner(safelist).clean(Jsoup.parse(html))
        clean.select("img[src]").filter(Trackers::isTracker).forEach { it.remove() }
        clean.outputSettings().prettyPrint(false)
        return clean.body().html()
    }

    /** One message in a printed conversation. Header values are plain text; they are escaped, never parsed. */
    data class PrintPart(
        val from: String,
        val to: String,
        val cc: String,
        val date: String,
        val html: String?,
        val plainText: String?,
    )

    /**
     * A whole conversation as one printable page: the subject, then each message's headers and cleaned body.
     * Remote content is never loaded (printing must not tell senders anything), and labels are passed in so they
     * can be translated.
     */
    fun printDocument(subject: String, parts: List<PrintPart>, labels: PrintLabels): String {
        val doc = Document.createShell("")
        val body = doc.body()
        body.appendElement("h1").addClass("print-subject").text(subject)
        for (part in parts) {
            val section = body.appendElement("section").addClass("print-message")
            val table = section.appendElement("table").addClass("print-headers")
            listOf(labels.from to part.from, labels.to to part.to, labels.cc to part.cc, labels.date to part.date)
                .filter { it.second.isNotBlank() }
                .forEach { (label, value) ->
                    val row = table.appendElement("tr")
                    row.appendElement("th").text(label)
                    row.appendElement("td").text(value)
                }
            val content = section.appendElement("div").addClass("print-body")
            if (part.html != null) {
                val clean = Cleaner(safelist).clean(Jsoup.parse(part.html))
                clean.select("img[src]").filter(Trackers::isTracker).forEach { it.remove() }
                content.append(clean.body().html())
            } else {
                content.appendElement("pre").text(part.plainText.orEmpty())
            }
        }
        return wrap(doc, allowRemoteContent = false, extraCss = PRINT_CSS)
    }

    data class PrintLabels(val from: String, val to: String, val cc: String, val date: String)

    /** Readable plain text from HTML, keeping paragraph and line breaks (used when quoting in replies). */
    fun toPlainText(html: String): String {
        val doc = Jsoup.parse(html)
        doc.select("script, style, head").remove()
        doc.select("br").after("\\n")
        doc.select("p, div, tr, li, h1, h2, h3, h4, h5, h6, blockquote").after("\\n")
        return doc.body().text()
            .replace("\\n", "\n")
            .lines()
            .joinToString("\n") { it.trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun plainTextToHtml(text: String, dark: Boolean = false): String {
        val doc = Document.createShell("")
        doc.body().appendElement("pre").text(text)
        return wrap(doc, allowRemoteContent = false, extraCss = if (dark) DARK_CSS else "")
    }

    private fun wrap(body: Document, allowRemoteContent: Boolean, extraCss: String = ""): String {
        val csp = if (allowRemoteContent) {
            "default-src 'none'; img-src https: http: data: cid:; style-src 'unsafe-inline'; font-src https: data:"
        } else {
            "default-src 'none'; img-src data: cid:; style-src 'unsafe-inline'"
        }
        body.outputSettings().prettyPrint(false).escapeMode(Entities.EscapeMode.base)
        return buildString {
            append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
            append("<meta http-equiv=\"Content-Security-Policy\" content=\"").append(csp).append("\">")
            append("<meta name=\"referrer\" content=\"no-referrer\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<style>").append(BASE_CSS.trimIndent()).append(extraCss.trimIndent()).append("</style></head><body>")
            append(body.body().html())
            append("</body></html>")
        }
    }
}
