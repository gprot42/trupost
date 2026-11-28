package io.github.gprot42.trupost.feature.compose

/**
 * The body after changing who a message is from, when the two senders have different signatures; null when the
 * body should stay as it is.
 *
 * A message that is still only the signature simply gets the new one. Otherwise the old signature is replaced
 * where it stands, but only in plain text that still contains it untouched: once the writer has formatted the
 * message or edited the signature, it is theirs and is left alone.
 */
internal fun swapSignature(body: String, html: String?, old: String, new: String): String? = when {
    old == new -> null
    body.isBlank() || body == old -> new
    html != null || old.isEmpty() || old !in body -> null
    // The first one is the writer's own; a later one would be inside a quoted message.
    else -> body.replaceFirst(old, new)
}
