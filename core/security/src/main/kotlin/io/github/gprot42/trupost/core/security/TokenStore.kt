package io.github.gprot42.trupost.core.security

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** Stores OAuth refresh tokens / IMAP passwords, keyed by account ID. */
interface TokenStore {
    suspend fun put(accountId: String, secret: String)
    suspend fun get(accountId: String): String?
    suspend fun remove(accountId: String)
}

private val Context.secretsDataStore by preferencesDataStore(name = "secrets")

/**
 * AES-256-GCM via Tink. The keyset is wrapped by a key in the Android Keystore,
 * so ciphertext on disk is useless without this device's hardware-backed key.
 * The account ID is bound as associated data so ciphertexts can't be swapped between accounts.
 */
@Singleton
class TinkTokenStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : TokenStore {

    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(Aead::class.java)
    }

    override suspend fun put(accountId: String, secret: String) {
        val ciphertext = aead.encrypt(secret.toByteArray(), accountId.toByteArray())
        val encoded = Base64.getEncoder().encodeToString(ciphertext)
        context.secretsDataStore.edit { it[key(accountId)] = encoded }
    }

    override suspend fun get(accountId: String): String? {
        val encoded = context.secretsDataStore.data.first()[key(accountId)] ?: return null
        val plain = aead.decrypt(Base64.getDecoder().decode(encoded), accountId.toByteArray())
        return String(plain)
    }

    override suspend fun remove(accountId: String) {
        context.secretsDataStore.edit { it.remove(key(accountId)) }
    }

    private fun key(accountId: String) = stringPreferencesKey("secret_$accountId")

    private companion object {
        const val KEYSET_NAME = "mail_secrets_keyset"
        const val KEYSET_PREFS = "mail_secrets_keyset_prefs"
        const val MASTER_KEY_URI = "android-keystore://mail_secrets_master_key"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class SecurityModule {
    @Binds
    abstract fun bindTokenStore(impl: TinkTokenStore): TokenStore
}
