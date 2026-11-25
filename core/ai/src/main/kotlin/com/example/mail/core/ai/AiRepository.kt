package com.example.mail.core.ai

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.mail.core.security.TokenStore
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/** What the user has set up. Keys themselves never leave [TokenStore]; this only says which exist. */
data class AiConfig(
    /** Null: AI is off (the default). */
    val provider: AiProvider? = null,
    val models: Map<AiProvider, String> = emptyMap(),
    val effort: GrokEffort = GrokEffort.FAST,
    val withKey: Set<AiProvider> = emptySet(),
    /** Providers the user has agreed to send mail text to (asked once each, at first use). */
    val consented: Set<AiProvider> = emptySet(),
) {
    fun model(p: AiProvider): String = models[p] ?: p.defaultModel

    /** A provider is chosen and has a key: the AI buttons are shown. */
    val ready: Boolean get() = provider != null && provider in withKey
}

private val Context.aiStore by preferencesDataStore(name = "ai")

@Singleton
class AiRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tokens: TokenStore,
) {
    private val providerKey = stringPreferencesKey("provider")
    private val effortKey = stringPreferencesKey("grok_effort")
    private val withKeyKey = stringSetPreferencesKey("with_key")
    private val consentKey = stringSetPreferencesKey("consented")

    val config: Flow<AiConfig> = context.aiStore.data.map { p ->
        AiConfig(
            provider = AiProvider.fromId(p[providerKey]),
            models = AiProvider.entries.mapNotNull { a -> p[modelKey(a)]?.let { a to it } }.toMap(),
            effort = p[effortKey]?.let { e -> GrokEffort.entries.firstOrNull { it.name == e } } ?: GrokEffort.FAST,
            withKey = p[withKeyKey].orEmpty().mapNotNull(AiProvider::fromId).toSet(),
            consented = p[consentKey].orEmpty().mapNotNull(AiProvider::fromId).toSet(),
        )
    }

    suspend fun current(): AiConfig = config.first()

    suspend fun setProvider(provider: AiProvider?) {
        context.aiStore.edit { if (provider == null) it.remove(providerKey) else it[providerKey] = provider.id }
    }

    /** Stored encrypted with a hardware-backed key, like account passwords. A blank key removes it. */
    suspend fun setKey(provider: AiProvider, key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) tokens.remove(slot(provider)) else tokens.put(slot(provider), trimmed)
        context.aiStore.edit {
            val have = it[withKeyKey].orEmpty()
            it[withKeyKey] = if (trimmed.isEmpty()) have - provider.id else have + provider.id
            // A new key may be someone else's account: ask again before sending mail with it.
            it[consentKey] = it[consentKey].orEmpty() - provider.id
        }
    }

    suspend fun key(provider: AiProvider): String? = tokens.get(slot(provider))

    suspend fun setModel(provider: AiProvider, model: String) {
        context.aiStore.edit { it[modelKey(provider)] = model.trim() }
    }

    suspend fun setEffort(effort: GrokEffort) {
        context.aiStore.edit { it[effortKey] = effort.name }
    }

    suspend fun setConsented(provider: AiProvider) {
        context.aiStore.edit { it[consentKey] = it[consentKey].orEmpty() + provider.id }
    }

    private fun modelKey(p: AiProvider) = stringPreferencesKey("model_${p.id}")

    private fun slot(p: AiProvider) = "ai:${p.id}"
}

@Module
@InstallIn(SingletonComponent::class)
object AiModule {
    @Provides
    @Singleton
    fun provideAiBackend(decorator: Optional<AiBackendDecorator>): AiBackend {
        val real = AiClient()
        return decorator.map { it.wrap(real) }.orElse(real)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AiDecoratorModule {
    @BindsOptionalOf
    abstract fun decorator(): AiBackendDecorator
}
