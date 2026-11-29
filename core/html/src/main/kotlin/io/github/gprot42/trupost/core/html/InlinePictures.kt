package io.github.gprot42.trupost.core.html

import java.util.UUID

/**
 * Pictures placed in the text of a message being written. The editor holds a marker, "[Picture 2]", where each one
 * goes; sending puts the picture itself there (`<img src="cid:…">`) in the formatted version, and the plain-text
 * version keeps the marker. The number lives in the picture's Content-ID, so it survives drafts and restarts.
 */
object InlinePictures {
    private val NUMBER = Regex("""^picture(\d+)\.""")

    /** A new Content-ID for picture [number]: unique, and naming the app so it never clashes with a quoted one. */
    fun newContentId(number: Int): String = "picture$number.${UUID.randomUUID()}@trupost"

    fun number(contentId: String): Int? = NUMBER.find(contentId)?.groupValues?.get(1)?.toIntOrNull()

    fun marker(number: Int) = "[Picture $number]"

    /** The marker for [contentId], or null if it isn't one of ours. */
    fun markerFor(contentId: String): String? = number(contentId)?.let(::marker)

    /** The next free number, after those already used by [contentIds]. */
    fun nextNumber(contentIds: List<String>): Int = (contentIds.mapNotNull(::number).maxOrNull() ?: 0) + 1

    /**
     * [html] with each picture's marker replaced by the picture. Returns the new HTML and the Content-IDs that
     * were placed; a picture whose marker was deleted from the text isn't placed (it goes as an attachment).
     */
    fun place(html: String, contentIds: List<String>): Pair<String, Set<String>> {
        val found = contentIds.mapNotNull { id -> markerFor(id)?.let { id to it } }.filter { (_, marker) -> marker in html }
        val out = found.fold(html) { text, (id, marker) ->
            text.replace(marker, """<img src="cid:$id" alt="${marker.trim('[', ']')}" style="max-width:100%;height:auto">""")
        }
        return out to found.map { it.first }.toSet()
    }
}
