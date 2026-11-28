package io.github.gprot42.trupost.core.ai

import android.content.res.Resources
import androidx.annotation.StringRes

@get:StringRes
val AiProvider.nameRes: Int
    get() = when (this) {
        AiProvider.XAI -> R.string.ai_provider_xai
        AiProvider.GEMINI -> R.string.ai_provider_gemini
        AiProvider.OPENROUTER -> R.string.ai_provider_openrouter
    }

/** What went wrong, in words that say what to do next. Anything unexpected is treated as a connection problem. */
fun Throwable.aiMessage(resources: Resources): String = when (this) {
    is AiException.BadKey -> resources.getString(R.string.ai_error_key)
    is AiException.RateLimited -> resources.getString(R.string.ai_error_rate)
    is AiException.UnknownModel -> resources.getString(R.string.ai_error_model, model)
    is AiException.NoAnswer -> resources.getString(R.string.ai_error_no_answer, reason)
    is AiException.Server -> resources.getString(R.string.ai_error_server, code, detail)
    else -> resources.getString(R.string.ai_error_offline)
}
