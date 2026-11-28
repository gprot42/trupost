package io.github.gprot42.trupost.core.data

import android.content.Context
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.Pgp
import io.github.gprot42.trupost.core.crypto.PgpDecrypted
import io.github.gprot42.trupost.core.crypto.PgpException
import io.github.gprot42.trupost.core.crypto.PgpPublicKey
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.security.TokenStore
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

    /**
     * Adds a post-quantum encryption subkey to the account's key. The key keeps its fingerprint and still opens
     * everything it could; its public half has grown, so correspondents need the new copy (Autocrypt sends it
     * along with your next mail to them). Null if the account has no key.
     */
    suspend fun addPostQuantum(accountId: String): PgpPublicKey? = withContext(Dispatchers.Default) {
        val secret = tokenStore.get(secretSlot(accountId)) ?: return@withContext null
        val upgraded = Pgp.addPostQuantum(secret)
        tokenStore.put(secretSlot(accountId), upgraded.secretArmored)
        importPublic(upgraded.publicArmored.toByteArray())
        MailLog.i(TAG, "added a post-quantum subkey")
        Pgp.publicFromSecret(upgraded.secretArmored)
    }

    suspend fun removeOwn(accountId: String) {
        ownKey(accountId)?.let { forget(it.info.fingerprint) }
        tokenStore.remove(secretSlot(accountId))
    }

    // ---- Other people's keys ----

    /**
     * A key file on the phone. [automatic] keys arrived in a mail header (Autocrypt) and are believed only until
     * you save a key for that person yourself; yours always wins.
     */
    private class Stored(val key: PgpPublicKey, val automatic: Boolean, val seenAtMillis: Long)

    private var stored: List<Stored>? = null

    /** Adds every public key found in [data]; returns them (empty if it held none). A newer copy replaces an older one. */
    suspend fun importPublic(data: ByteArray): List<PgpPublicKey> = withContext(Dispatchers.IO) {
        val found = Pgp.readPublicKeys(data)
        if (found.isNotEmpty()) {
            dir.mkdirs()
            found.forEach {
                File(dir, "${it.info.fingerprint}$MANUAL").writeText(it.armored)
                File(dir, "${it.info.fingerprint}$AUTOMATIC").delete()
            }
            reload()
        }
        found
    }

    /**
     * Remembers a key that came in an Autocrypt header from [address]. Ignored if the key isn't for that address,
     * can't encrypt, or you already saved that same key yourself. Returns how many keys were kept.
     */
    suspend fun importAutomatic(address: String, data: ByteArray): Int = withContext(Dispatchers.IO) {
        val a = address.trim().lowercase()
        val (saved, usable) = Pgp.readPublicKeys(data).filter { it.info.canEncrypt && a in it.info.emails }
            .partition { File(dir, "${it.info.fingerprint}$MANUAL").exists() }
        // A key you saved yourself that now arrives with a post-quantum subkey is the same key, grown: its owner's
        // primary key signed the subkey on, which is checked before the subkey counts. Keep the fuller copy.
        val grown = saved.filter { it.info.postQuantum && !isPostQuantum(File(dir, "${it.info.fingerprint}$MANUAL")) }
        grown.forEach { File(dir, "${it.info.fingerprint}$MANUAL").writeText(it.armored) }
        if (grown.isNotEmpty() && usable.isEmpty()) reload()
        if (usable.isNotEmpty()) {
            dir.mkdirs()
            // Rewritten even when unchanged: the file's time records when this key was last seen in use.
            usable.forEach { File(dir, "${it.info.fingerprint}$AUTOMATIC").writeText(it.armored) }
            reload()
        }
        usable.size
    }

    private fun isPostQuantum(file: File): Boolean =
        runCatching { Pgp.readPublicKeys(file.readBytes()) }.getOrDefault(emptyList()).any { it.info.postQuantum }

    // ---- Backup ----

    /** Every public key on the phone, as stored, and whether it arrived by Autocrypt. */
    suspend fun exportKnown(): List<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        dir.listFiles { f -> f.name.endsWith(MANUAL) }.orEmpty().map { it.readText() to it.name.endsWith(AUTOMATIC) }
    }

    /** Puts public keys from a backup back; a key already saved by hand stays saved by hand. */
    suspend fun restoreKnown(keys: List<Pair<String, Boolean>>) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        keys.mapNotNull { (armored, automatic) -> Pgp.readPublicKeys(armored.toByteArray()).firstOrNull()?.let { it to automatic } }
            .filterNot { (key, automatic) -> automatic && File(dir, "${key.info.fingerprint}$MANUAL").exists() }
            .forEach { (key, automatic) -> File(dir, key.info.fingerprint + if (automatic) AUTOMATIC else MANUAL).writeText(key.armored) }
        reload()
        Unit
    }

    /** Own secret keys by account, unprotected: only ever written into an encrypted backup. */
    suspend fun exportOwnSecrets(): Map<String, String> =
        accountDao.getAll().mapNotNull { a -> tokenStore.get(secretSlot(a.id))?.let { a.id to it } }.toMap()

    suspend fun restoreOwnSecret(accountId: String, armored: String) {
        val key = Pgp.importSecret(armored, null)
        tokenStore.put(secretSlot(accountId), key.secretArmored)
        importPublic(key.publicArmored.toByteArray())
    }

    suspend fun forget(fingerprint: String) = withContext(Dispatchers.IO) {
        // The name is built from hex digits only, so it can't point outside the folder.
        val name = fingerprint.filter { it.isLetterOrDigit() }
        File(dir, "$name$MANUAL").delete()
        File(dir, "$name$AUTOMATIC").delete()
        reload()
        Unit
    }

    private suspend fun all(): List<Stored> = stored ?: withContext(Dispatchers.IO) { reload() }

    suspend fun refresh() {
        all()
    }

    private fun reload(): List<Stored> {
        val files = dir.listFiles { f -> f.name.endsWith(MANUAL) }.orEmpty()
        val read = files.flatMap { f ->
            val automatic = f.name.endsWith(AUTOMATIC)
            runCatching { Pgp.readPublicKeys(f.readBytes()) }.getOrDefault(emptyList()).map { Stored(it, automatic, f.lastModified()) }
        }
        stored = read
        _keys.value = read.sortedBy { it.automatic }.map { it.key }.distinctBy { it.info.fingerprint }
            .sortedBy { it.info.emails.firstOrNull().orEmpty() }
        return read
    }

    /**
     * Usable keys for one address: the ones you saved yourself, or failing that the key most recently seen in
     * that person's mail headers.
     */
    suspend fun keysFor(address: String): List<PgpPublicKey> {
        val a = address.trim().lowercase()
        val theirs = all().filter { it.key.info.canEncrypt && a in it.key.info.emails }
        val saved = theirs.filterNot { it.automatic }
        if (saved.isNotEmpty()) return saved.map { it.key }
        return listOfNotNull(theirs.maxByOrNull { it.seenAtMillis }?.key)
    }

    /** Of [addresses], those we can't encrypt to. */
    suspend fun missingKeys(addresses: List<String>): List<String> = addresses.filter { keysFor(it).isEmpty() }

    /** The Autocrypt header for mail from [address], if it is this account's own address and the account has a key. */
    suspend fun autocryptHeader(account: Account, address: String): String? {
        if (!address.equals(account.email, ignoreCase = true)) return null
        val own = ownKey(account.id.value) ?: return null
        return runCatching { Autocrypt.headerValue(account.email.lowercase(), Pgp.autocryptKeydata(own.armored)) }.getOrNull()
    }

    /** The secret key locked with [passphrase], as text for a backup file. Null if the account has no key. */
    suspend fun backup(accountId: String, passphrase: CharArray): String? = withContext(Dispatchers.Default) {
        tokenStore.get(secretSlot(accountId))?.let { Pgp.exportSecret(it, passphrase) }
    }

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
        Pgp.decrypt(data, secrets, all().map { it.key.armored })
    }

    suspend fun hasAnyOwnKey(): Boolean = accountDao.getAll().any { tokenStore.get(secretSlot(it.id)) != null }

    private fun secretSlot(accountId: String) = "pgp-secret:$accountId"

    private companion object {
        const val TAG = "Pgp"

        /** File name endings. An automatic key's name also ends in the manual ending, so one listing finds both. */
        const val MANUAL = ".asc"
        const val AUTOMATIC = ".auto.asc"
    }
}
