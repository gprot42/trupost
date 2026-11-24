package com.example.mail.core.html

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

    fun sanitizeHtml(html: String, allowRemoteContent: Boolean): String {
        val clean = Cleaner(safelist).clean(Jsoup.parse(html))
        // Tracking pixels go, always: loading images must never mean "tell the sender I opened this".
        clean.select("img[src]").filter(Trackers::isTracker).forEach { it.remove() }
        clean.select("a[href]").forEach { it.attr("rel", "noopener noreferrer nofollow") }
        return wrap(clean, allowRemoteContent)
    }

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

    fun plainTextToHtml(text: String): String {
        val doc = Document.createShell("")
        doc.body().appendElement("pre").text(text)
        return wrap(doc, allowRemoteContent = false)
    }

    private fun wrap(body: Document, allowRemoteContent: Boolean): String {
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
            append("<style>").append(BASE_CSS.trimIndent()).append("</style></head><body>")
            append(body.body().html())
            append("</body></html>")
        }
    }
}
