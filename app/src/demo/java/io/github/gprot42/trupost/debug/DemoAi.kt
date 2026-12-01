package io.github.gprot42.trupost.debug

import io.github.gprot42.trupost.core.ai.AiBackend
import io.github.gprot42.trupost.core.ai.AiBackendDecorator
import io.github.gprot42.trupost.core.ai.AiProvider
import io.github.gprot42.trupost.core.ai.AiRequest
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay
import javax.inject.Inject

/**
 * Debug builds only: the API key "demo" answers with canned text and makes no network call, so the AI screens
 * can be tried without an account. Any other key goes to the real provider as usual.
 */
class DemoAiDecorator @Inject constructor() : AiBackendDecorator {
    override fun wrap(real: AiBackend): AiBackend = object : AiBackend {
        override suspend fun complete(request: AiRequest): String {
            if (request.apiKey != DEMO_KEY) return real.complete(request)
            delay(THINKING_MS)
            return when {
                "single word OK" in request.system -> "OK"
                "Summarise" in request.system -> "Demo summary: the sender proposes a plan and asks you to confirm. Nothing has been decided yet."
                "needs to do" in request.system -> "- Reply to confirm\n- Check the date mentioned"
                "Translate this email" in request.system ->
                    "Demo translation " + request.system.substringAfter("conversation ").substringBefore(".") + " (no AI service was contacted)."
                "Rewrite" in request.system -> "Demo rewrite of your text."
                "Write the body" in request.system -> "Hi,\n\nThanks for your message. That works for me.\n\nBest,\nDemo"
                else -> "Demo answer (no AI service was contacted)."
            }
        }

        override suspend fun models(provider: AiProvider, apiKey: String): List<String> =
            if (apiKey == DEMO_KEY) listOf(provider.defaultModel, "demo-small", "demo-large") else real.models(provider, apiKey)
    }

    private companion object {
        const val DEMO_KEY = "demo"
        const val THINKING_MS = 800L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DemoAiModule {
    @Binds
    abstract fun bindDecorator(impl: DemoAiDecorator): AiBackendDecorator
}
