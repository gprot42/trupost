package io.github.gprot42.trupost.providers.graph

import io.github.gprot42.trupost.core.model.SearchFilters

/**
 * The value of Graph's `$search`: the words, then the filters Outlook's search language (KQL) has properties for.
 * Unread, starred and the date are left to the app, which filters the stored results itself. Null when there is
 * nothing the server could search for.
 */
internal fun graphSearchQuery(text: String, filters: SearchFilters): String? {
    fun clean(s: String) = s.replace(Regex("""["\\():]"""), " ").replace(Regex("""\s+"""), " ").trim()
    val terms = buildList {
        clean(text).takeIf { it.isNotEmpty() }?.let { add(it) }
        clean(filters.from).split(Regex("""\s+""")).filter { it.isNotEmpty() }.forEach { add("from:$it") }
        if (filters.hasAttachments) add("hasAttachments:true")
    }
    return if (terms.isEmpty()) null else "\"" + terms.joinToString(" ") + "\""
}
