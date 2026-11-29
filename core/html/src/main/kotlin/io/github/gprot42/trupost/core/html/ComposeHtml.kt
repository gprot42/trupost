package io.github.gprot42.trupost.core.html

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

/**
 * The HTML side of a message being written: turning plain text into editor HTML, deciding whether a message needs an
 * HTML part at all, and building that part (with the quoted original shown properly instead of as "> " lines).
 */
object ComposeHtml {
    /** What the editor can produce. Anything else in a draft's HTML is dropped before sending. */
    private val allowed: Safelist = Safelist.basic().addTags("u", "s", "h1", "h2", "h3")

    private val QUOTE_INTRO = Regex("""^On .+ wrote:$""")
    private val PLAIN_TAGS = setOf("p", "br", "div", "span", "body", "html", "head", "#root")

    /** The original message a reply quotes, to show it in the reply's HTML as it looked. */
    data class Original(
        val html: String?,
        /** The "> …" lines the reply started with. The original's HTML is used only if these are still intact. */
        val quotedLines: List<String>,
    )

    /** Plain text as editor HTML: one paragraph per line, blank lines kept. */
    fun fromPlain(text: String): String = text.split('\n').joinToString("") { line ->
        if (line.isBlank()) "<p><br></p>" else "<p>" + escape(line) + "</p>"
    }

    /**
     * [html] made safe to load into the editor, which drops a lone space between two styled words
     * ("<b>a</b> <i>b</i>" would come back as "ab"): the space moves inside the neighbouring element.
     */
    fun forEditor(html: String): String {
        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings().prettyPrint(false)
        doc.body().select("*").flatMap { it.textNodes() }
            .filter { it.isBlank && it.wholeText.isNotEmpty() }
            .forEach { space ->
                val next = (space.nextSibling() as? Element)?.takeIf { it.isInline() }
                val previous = (space.previousSibling() as? Element)?.takeIf { it.isInline() }
                if (next != null && previous != null) {
                    next.prependText(" ")
                    space.remove()
                }
            }
        return doc.body().html()
    }

    private fun Element.isInline() = !isBlock && normalName() != "br"

    /**
     * The formatting of a draft written in another mail app, as HTML the editor can load; null if it has none worth
     * keeping, or has a quoted message (which the editor would flatten: the plain text keeps it as "> " lines).
     */
    fun fromForeign(html: String): String? {
        val doc = Jsoup.parseBodyFragment(html)
        if (doc.select("blockquote").isNotEmpty()) return null
        doc.select("div").forEach { it.tagName("p") }
        val clean = Cleaner(allowed).clean(doc)
        clean.outputSettings().prettyPrint(false)
        return clean.body().html().takeIf(::hasFormatting)
    }

    /** True if [html] has bold, links, lists… anything a plain-text message can't carry. */
    fun hasFormatting(html: String?): Boolean =
        html != null && Jsoup.parseBodyFragment(html).body().allElements.any { it.normalName() !in PLAIN_TAGS }

    /**
     * The HTML part to send, or null when plain text says it all: no formatting, and no formatted original to show.
     * [editorHtml] may be null for a draft written before formatting existed; [plain] is used then.
     */
    fun forSending(editorHtml: String?, plain: String, original: Original?, forceHtml: Boolean = false): String? {
        val doc = Cleaner(allowed).clean(Jsoup.parseBodyFragment(editorHtml ?: fromPlain(plain)))
        doc.outputSettings().prettyPrint(false)
        val body = doc.body()
        val quote = quoteOf(body)
        val lines = quote.map { it.text().trimEnd() }.filter { it.isNotEmpty() }

        // Exactly as generated: nothing trimmed, nothing typed between the lines. Only then is it safe to show the
        // original's own HTML; otherwise the reader gets precisely the lines the writer left in.
        val originalHtml = original?.html
            ?.takeIf { quote.isNotEmpty() && lines.map(::squash) == original.quotedLines.map(::squash).filter(String::isNotEmpty) }
        if (!forceHtml && !hasFormatting(editorHtml) && originalHtml == null) return null

        quote.forEach { it.remove() }
        // One line per block without the gaps mail apps put around paragraphs.
        body.children().forEach {
            when (it.normalName()) {
                "p" -> it.tagName("div")
                "br" -> it.wrap("<div></div>")
            }
        }
        if (quote.isNotEmpty()) {
            val block = body.appendElement("blockquote")
                .attr("style", "margin:0 0 0 .8ex;border-left:1px solid #ccc;padding-left:1ex")
            if (originalHtml != null) {
                block.append(HtmlSanitizer.sanitizeFragment(originalHtml))
            } else {
                lines.forEach { line -> block.appendElement("div").text(line.removePrefix(">").removePrefix(" ")) }
            }
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body>" + body.html() + "</body></html>"
    }

    /** The blocks after "On … wrote:", if every line of them is still a "> " line; empty otherwise. */
    private fun quoteOf(body: Element): List<Element> {
        val children = body.children().toList()
        val intro = children.indexOfFirst { QUOTE_INTRO.matches(it.text().trim()) }
        if (intro < 0) return emptyList()
        val after = children.drop(intro + 1)
        val lines = after.map { it.text().trim() }.filter { it.isNotEmpty() }
        return if (lines.isNotEmpty() && lines.all { it.startsWith(">") }) after else emptyList()
    }

    /** Compared ignoring spacing, which HTML doesn't keep. Words can't be added or removed that way. */
    private fun squash(line: String) = line.trim().replace(Regex("\\s+"), " ")

    private fun escape(s: String) = Element("p").text(s).html()
}
