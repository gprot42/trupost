package io.github.gprot42.trupost.feature.thread

import android.content.Context
import android.os.Build
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.ai.MailPrompts
import io.github.gprot42.trupost.core.model.MessageDetail
import java.util.Locale

/**
 * Which language a message is written in, worked out by the phone's own text classifier: nothing leaves the
 * device, and a phone without one (or Android before 10) simply gives no answer. Used only to offer "Translate".
 */
internal object LanguageGuess {
    /**
     * The text worth judging: the newest message's subject and its own words. Link addresses are left out and the
     * formatted version is preferred, because a newsletter's plain version is mostly tracking addresses, which
     * drowned out the language and left the phone unsure.
     */
    fun sample(messages: List<MessageDetail>): String {
        val newest = messages.lastOrNull() ?: return ""
        val words = MailPrompts.readable(newest) ?: newest.summary.snippet
        return (newest.summary.subject + ".\n" + words).trim().take(SAMPLE_CHARS)
    }

    /** The language tag of [text] when the phone is confident about it; null when unsure, too short or unsupported. */
    @Suppress("TooGenericExceptionCaught") // a classifier that fails only means no suggestion
    fun detect(context: Context, text: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || text.length < MIN_CHARS) return null
        return try {
            val classifier = context.getSystemService(TextClassificationManager::class.java)?.textClassifier ?: return null
            val result = classifier.detectLanguage(TextLanguage.Request.Builder(text).build())
            if (result.localeHypothesisCount == 0) return null
            val top = result.getLocale(0)
            top.toLanguageTag().takeIf { result.getConfidenceScore(top) >= CONFIDENT }
        } catch (e: Exception) {
            MailLog.w("LanguageGuess", "the phone could not tell the language", e)
            null
        }
    }

    /** [detected] is worth translating when it's a different language from [target] (scripts and regions aside). */
    fun differs(detected: String?, target: String): Boolean {
        val language = detected?.let { Locale.forLanguageTag(it).language }.orEmpty()
        return language.isNotEmpty() && language != "und" && language != Locale.forLanguageTag(target).language
    }

    private const val SAMPLE_CHARS = 1500
    private const val MIN_CHARS = 40
    private const val CONFIDENT = 0.6f
}
