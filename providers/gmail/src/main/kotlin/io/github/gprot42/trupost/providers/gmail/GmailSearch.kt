package io.github.gprot42.trupost.providers.gmail

import io.github.gprot42.trupost.core.model.SearchFilters

/** The words and filters of a search in Gmail's own search language, the one its search box takes. */
internal fun gmailSearchQuery(text: String, filters: SearchFilters): String = buildList {
    if (text.isNotBlank()) add(text.trim())
    // Brackets and quotes would change what the operator applies to.
    val from = filters.from.replace(Regex("""[()"{}]"""), " ").trim()
    if (from.isNotEmpty()) add("from:($from)")
    if (filters.hasAttachments) add("has:attachment")
    if (filters.unread) add("is:unread")
    if (filters.starred) add("is:starred")
    filters.since?.let { add("after:${it.epochSecond}") }
}.joinToString(" ")
