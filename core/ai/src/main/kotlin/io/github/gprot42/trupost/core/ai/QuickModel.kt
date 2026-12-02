package io.github.gprot42.trupost.core.ai

/**
 * Which of a provider's models to translate with. Translating needs no deliberation, and a model that thinks before
 * it writes kept people waiting twenty seconds for a short email; a quick model starts writing almost at once. So
 * for Grok the quickest text model on the account's own list is used, whatever model is chosen for other questions.
 */
object QuickModel {
    /** The quickest Grok text model in [models], or null when none looks quick (the chosen model is then used). */
    fun pick(models: List<String>): String? = models
        .filter { id -> id.startsWith("grok") && OTHER_KINDS.none { it in id } }
        .mapNotNull { id -> rank(id)?.let { it to id } }
        // Best kind first; among equals, the newest name.
        .sortedWith(compareBy<Pair<Int, String>> { it.first }.thenByDescending { it.second })
        .firstOrNull()?.second

    private fun rank(id: String): Int? = when {
        "non-reasoning" in id -> 0
        "fast" in id -> 1
        "mini" in id -> 2
        else -> null
    }

    /** Models for pictures, speech and code: not for translating mail. */
    private val OTHER_KINDS = listOf("image", "imagine", "vision", "video", "voice", "audio", "code", "embed")
}
