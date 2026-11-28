package com.example.mail.core.data

import android.content.Context
import com.example.mail.core.common.MailLog
import com.example.mail.core.crypto.Pgp
import com.example.mail.core.crypto.PgpDecrypted
import com.example.mail.core.crypto.PgpException
import com.example.mail.core.crypto.PgpPublicKey
import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.model.Account
import com.example.mail.core.security.TokenStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** A recipient we hold no usable OpenPGP key for, so a message can't be encrypted to them. */
class MissingPgpKeyException(val addresses: List<String>) : Exception("no OpenPGP key for ${addresses.joinToString()}")

/**
 * OpenPGP keys and what is done with them. Everything happens on the phone.
 *
 * - Your own secret keys (one per account) sit in the [TokenStore], encrypted with a key held in the phone's secure
 *   hardware, and never leave the app unless you export them.
 * - Other people's public keys are plain files in the app's private storage: they are public by nature.
 */
@Singleton
class PgpRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val tokenStore: TokenStore,
    private val accountDao: AccountDao,
) {
    private val dir = File(context.filesDir, "pgp-keys")
    private val _keys = MutableStateFlow<List<PgpPublicKey>?>(null)

    /** Every public key the app knows (yours included); null until first read. */
    val knownKeys: StateFlow<List<PgpPublicKey>?> = _keys.asStateFlow()

    // ---- Your own keys ----

    suspend fun ownKey(accountId: String): PgpPublicKey? =
        tokenStore.get(secretSlot(accountId))?.let { secret -> runCatching { Pgp.publicFromSecret(secret) }.getOrNull() }

    /** Makes a new key for the account (a few seconds of work) and remembers its public half among the known keys. */
    suspend fun generate(account: Account): PgpPublicKey = withContext(Dispatchers.Default) {
        val made = Pgp.generate(account.displayName, account.email)
        tokenStore.put(secretSlot(account.id.value), made.secretArmored)
        importPublic(made.publicArmored.toByteArray())
        MailLog.i(TAG, "generated a key")
        Pgp.publicFromSecret(made.secretArmored)
    }

    /** Uses a key made elsewhere (exported from another mail app) for this account. */
    suspend fun importSecret(account: Account, armored: String, passphrase: CharArray?): PgpPublicKey = withContext(Dispatchers.Default) {
        val imported = Pgp.importSecret(armored, passphrase)
        tokenStore.put(secretSlot(account.id.value), imported.secretArmored)
        importPublic(imported.publicArmored.toByteArray())
        Pgp.publicFromSecret(imported.secretArmored)
    }

    /** The secret key as text, for a backup or another device. Whoever has it can read your encrypted mail. */
    suspend fun exportSecret(accountId: String): String? = tokenStore.get(secretSlot(accountId))

    suspend fun removeOwn(accountId: String) {
        ownKey(accountId)?.let { forget(it.info.fingerprint) }
        tokenStore.remove(secretSlot(accountId))
    }

    // ---- Other people's keys ----

    /** Adds every public key found in [data]; returns them (empty if it held none). A newer copy replaces an older one. */
    suspend fun importPublic(data: ByteArray): List<PgpPublicKey> = withContext(Dispatchers.IO) {
        val found = Pgp.readPublicKeys(data)
        if (found.isNotEmpty()) {
            dir.mkdirs()
            found.forEach { File(dir, "${it.info.fingerprint}.asc").writeText(it.armored) }
            _keys.value = readAll()
        }
        found
    }

    suspend fun forget(fingerprint: String) = withContext(Dispatchers.IO) {
        // The name is built from hex digits only, so it can't point outside the folder.
        File(dir, "${fingerprint.filter { it.isLetterOrDigit() }}.asc").delete()
        _keys.value = readAll()
    }

    private suspend fun all(): List<PgpPublicKey> = _keys.value ?: withContext(Dispatchers.IO) { readAll().also { _keys.value = it } }

    suspend fun refresh() {
        all()
    }

    private fun readAll(): List<PgpPublicKey> = dir.listFiles { f -> f.extension == "asc" }.orEmpty()
        .flatMap { f -> runCatching { Pgp.readPublicKeys(f.readBytes()) }.getOrDefault(emptyList()) }
        .sortedBy { it.info.emails.firstOrNull().orEmpty() }

    /** Usable keys for one address. */
    suspend fun keysFor(address: String): List<PgpPublicKey> {
        val a = address.trim().lowercase()
        return all().filter { it.info.canEncrypt && a in it.info.emails }
    }

    /** Of [addresses], those we can't encrypt to. */
    suspend fun missingKeys(addresses: List<String>): List<String> = addresses.filter { keysFor(it).isEmpty() }

    // ---- Using them ----

    /** Encrypts to yourself only: how an unfinished encrypted message is kept. Null if the account has no key. */
    suspend fun encryptToSelf(accountId: String, text: String): String? = withContext(Dispatchers.Default) {
        val own = ownKey(accountId) ?: return@withContext null
        Pgp.encrypt(text.toByteArray(Charsets.UTF_8), listOf(own.armored)).toString(Charsets.US_ASCII)
    }

    /**
     * Encrypts [content] to every recipient and to yourself (so you can read your own sent mail), signed with your
     * key. Throws [MissingPgpKeyException] naming anyone without a key.
     */
    suspend fun encryptFor(accountId: String, recipients: List<String>, content: ByteArray): String = withContext(Dispatchers.Default) {
        val secret = tokenStore.get(secretSlot(accountId)) ?: throw MissingPgpKeyException(listOf("yourself"))
        val missing = missingKeys(recipients)
        if (missing.isNotEmpty()) throw MissingPgpKeyException(missing)
        val keys = recipients.flatMap { keysFor(it) }.map { it.armored } + Pgp.publicFromSecret(secret).armored
        Pgp.encrypt(content, keys.distinct(), signWithSecretArmored = secret).toString(Charsets.US_ASCII)
    }

    /** Decrypts with whichever of your keys fits, and checks the signature against the keys you know. */
    suspend fun decrypt(data: ByteArray): PgpDecrypted = withContext(Dispatchers.Default) {
        val secrets = accountDao.getAll().mapNotNull { tokenStore.get(secretSlot(it.id)) }
        if (secrets.isEmpty()) throw PgpException.NoMatchingKey(emptyList())
        Pgp.decrypt(data, secrets, all().map { it.armored })
    }

    suspend fun hasAnyOwnKey(): Boolean = accountDao.getAll().any { tokenStore.get(secretSlot(it.id)) != null }

    private fun secretSlot(accountId: String) = "pgp-secret:$accountId"

    private companion object {
        const val TAG = "Pgp"
    }
}
