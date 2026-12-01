package io.github.gprot42.trupost.core.ai

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.gprot42.trupost.core.security.TokenStore
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** Signed in to xAI with a SuperGrok subscription: the account shown ("" if xAI gave no email). Null: not signed in. */
    val xaiAccount: String? = null,
    /** The language "Translate" turns a conversation into: a code from [TranslateLanguages]. */
    val translateTo: String = TranslateLanguages.DEFAULT,
) {
    fun model(p: AiProvider): String = models[p] ?: p.defaultModel

    /** Providers that can be used now: those with a key, and xAI when signed in with SuperGrok. */
    val usable: Set<AiProvider> get() = withKey + setOfNotNull(AiProvider.XAI.takeIf { xaiAccount != null })

    /** A provider is chosen and can be used: the AI buttons are shown. */
    val ready: Boolean get() = provider != null && provider in usable
}

private val Context.aiStore by preferencesDataStore(name = "ai")

@Singleton
class AiRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tokens: TokenStore,
    private val xai: XaiSignIn,
) {
    private val xaiAccountKey = stringPreferencesKey("xai_account")
    private val refreshing = Mutex()

    private val providerKey = stringPreferencesKey("provider")
    private val effortKey = stringPreferencesKey("grok_effort")
    private val withKeyKey = stringSetPreferencesKey("with_key")
    private val consentKey = stringSetPreferencesKey("consented")
    private val translateKey = stringPreferencesKey("translate_to")

    val config: Flow<AiConfig> = context.aiStore.data.map { p ->
        AiConfig(
            provider = AiProvider.fromId(p[providerKey]),
            models = AiProvider.entries.mapNotNull { a -> p[modelKey(a)]?.let { a to it } }.toMap(),
            effort = p[effortKey]?.let { e -> GrokEffort.entries.firstOrNull { it.name == e } } ?: GrokEffort.FAST,
            withKey = p[withKeyKey].orEmpty().mapNotNull(AiProvider::fromId).toSet(),
            xaiAccount = p[xaiAccountKey],
            consented = p[consentKey].orEmpty().mapNotNull(AiProvider::fromId).toSet(),
            translateTo = TranslateLanguages.parse(p[translateKey]),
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

    /** What to authenticate with: for xAI, the SuperGrok sign-in when there is one, otherwise the saved key. */
    suspend fun key(provider: AiProvider): String? =
        (if (provider == AiProvider.XAI) xaiAccessToken() else null) ?: tokens.get(slot(provider))

    /** Keeps the tokens from an approved SuperGrok sign-in (encrypted, like keys). */
    suspend fun saveXaiSignIn(fresh: XaiTokens, now: Long = System.currentTimeMillis()) {
        storeXai(fresh, keepRefresh = null, now = now)
        context.aiStore.edit {
            it[xaiAccountKey] = XaiSignIn.emailOf(fresh.accessToken).orEmpty()
            // A different account may now be in use: ask again before sending mail with it.
            it[consentKey] = it[consentKey].orEmpty() - AiProvider.XAI.id
        }
    }

    suspend fun signOutXai() {
        tokens.remove(XAI_SESSION)
        context.aiStore.edit { it.remove(xaiAccountKey) }
    }

    /** A usable access token, refreshed when it's about to run out; null when not signed in. */
    private suspend fun xaiAccessToken(now: Long = System.currentTimeMillis()): String? = refreshing.withLock {
        val saved = tokens.get(XAI_SESSION)?.split('\n') ?: return@withLock null
        val (access, refresh) = saved[0] to saved.getOrNull(1).orEmpty()
        val expiresAt = saved.getOrNull(2)?.toLongOrNull() ?: 0
        when {
            expiresAt > now + REFRESH_EARLY_MS -> access
            // Sign-in can't be renewed: BadKey tells the user to sign in again.
            refresh.isEmpty() -> if (expiresAt > now) access else throw AiException.BadKey()
            else -> xai.refresh(refresh).also { storeXai(it, keepRefresh = refresh, now = now) }.accessToken
        }
    }

    private suspend fun storeXai(t: XaiTokens, keepRefresh: String?, now: Long) {
        val expiresAt = now + t.expiresInSeconds * MILLIS
        tokens.put(XAI_SESSION, listOf(t.accessToken, t.refreshToken ?: keepRefresh.orEmpty(), expiresAt.toString()).joinToString("\n"))
    }

    suspend fun setModel(provider: AiProvider, model: String) {
        context.aiStore.edit { it[modelKey(provider)] = model.trim() }
    }

    suspend fun setEffort(effort: GrokEffort) {
        context.aiStore.edit { it[effortKey] = effort.name }
    }

    suspend fun setTranslateTo(code: String) {
        context.aiStore.edit { it[translateKey] = TranslateLanguages.parse(code) }
    }

    suspend fun setConsented(provider: AiProvider) {
        context.aiStore.edit { it[consentKey] = it[consentKey].orEmpty() + provider.id }
    }

    private fun modelKey(p: AiProvider) = stringPreferencesKey("model_${p.id}")

    private fun slot(p: AiProvider) = "ai:${p.id}"

    private companion object {
        const val XAI_SESSION = "ai:xai:session"
        const val REFRESH_EARLY_MS = 120_000L
        const val MILLIS = 1000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AiModule {
    @Provides
    @Singleton
    fun provideXaiSignIn(): XaiSignIn = XaiSignIn()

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
