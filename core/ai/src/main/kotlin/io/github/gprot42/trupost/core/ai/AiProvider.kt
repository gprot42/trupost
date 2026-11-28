package io.github.gprot42.trupost.core.ai

/**
 * The AI services the app can talk to, each with the user's own API key. Nothing is sent to any of them unless
 * the user picks one, adds a key and taps an AI action.
 */
enum class AiProvider(
    val id: String,
    val baseUrl: String,
    /** Used until the provider's own model list has been loaded; model names change often. */
    val defaultModel: String,
    /** Where to create an API key. */
    val keyUrl: String,
    /** Who receives the text, for the "what gets sent" notice. */
    val company: String,
) {
    XAI("xai", "https://api.x.ai/v1/", "grok-4.7", "https://console.x.ai", "xAI"),
    GEMINI("gemini", "https://generativelanguage.googleapis.com/v1beta/", "gemini-3.5-flash", "https://aistudio.google.com/apikey", "Google"),
    OPENROUTER("openrouter", "https://openrouter.ai/api/v1/", "openrouter/auto", "https://openrouter.ai/keys", "OpenRouter and the model's provider"),
    ;

    companion object {
        fun fromId(id: String?): AiProvider? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Grok's thinking modes, as on grok.com. Heavy is the slowest and most thorough (and costs the most);
 * Fast is plenty for summaries and short replies.
 */
enum class GrokEffort(val api: String) { FAST("low"), AUTO("medium"), EXPERT("high"), HEAVY("xhigh") }

/** Why an AI request failed, in terms the user can act on. */
sealed class AiException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class BadKey : AiException("the provider rejected the API key")
    class RateLimited : AiException("rate limit or quota reached")
    class UnknownModel(val model: String) : AiException("the provider doesn't have model $model")
    class NoAnswer(val reason: String) : AiException("no answer: $reason")
    class Offline(cause: Throwable) : AiException("couldn't reach the provider", cause)
    class Server(val code: Int, val detail: String) : AiException("provider error $code: $detail")
}
