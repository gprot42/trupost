package io.github.gprot42.trupost.core.ai

import java.util.Locale

/** The languages "Translate" can turn a conversation into. Stored as language codes; English unless changed. */
object TranslateLanguages {
    const val DEFAULT = "en"

    val CODES = listOf(
        "en", "es", "pt", "de", "fr", "it", "nl", "sv", "da", "nb", "fi", "pl", "cs", "ro", "hu", "el", "tr",
        "uk", "ru", "ar", "he", "hi", "id", "vi", "th", "zh-Hans", "zh-Hant", "ja", "ko",
    )

    /** A stored value, or [DEFAULT] if it is missing or not one of ours. */
    fun parse(stored: String?): String = CODES.firstOrNull { it == stored } ?: DEFAULT

    /** The language's name in English, for the request to the AI ("Simplified Chinese", "German"). */
    fun englishName(code: String): String = name(code, Locale.ENGLISH)

    /** The language's name as the reader calls it, starting with a capital so it can stand alone in a list. */
    fun displayName(code: String, locale: Locale = Locale.getDefault()): String =
        name(code, locale).replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }

    private fun name(code: String, locale: Locale): String {
        // Our own codes, and any other language tag (the language a message was found to be written in).
        val language = Locale.forLanguageTag(code).takeIf { it.language.isNotEmpty() } ?: Locale.forLanguageTag(DEFAULT)
        return language.getDisplayName(locale).ifBlank { language.toLanguageTag() }
    }
}
