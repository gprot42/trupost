package io.github.gprot42.trupost.core.data

/** What goes inside a draft kept encrypted: its text and, if it has formatting, the HTML as well. */
object SealedDraft {
    data class Content(val text: String, val html: String?)

    fun join(text: String, html: String?): String = if (html == null) text else text + SEPARATOR + html

    /** [storedHtml] is what older versions kept beside the encrypted text instead of inside it. */
    fun split(opened: String, storedHtml: String? = null): Content {
        val at = opened.indexOf(SEPARATOR)
        return if (at < 0) Content(opened, storedHtml) else Content(opened.substring(0, at), opened.substring(at + SEPARATOR.length))
    }

    /** Control characters no keyboard types, so nothing written can be mistaken for it. */
    private const val SEPARATOR = "\u001E\u0002html\u0002\u001E"
}
