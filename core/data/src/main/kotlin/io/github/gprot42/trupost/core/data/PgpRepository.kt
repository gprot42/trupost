package io.github.gprot42.trupost.core.data

import android.content.Context
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.Pgp
import io.github.gprot42.trupost.core.crypto.PgpDecrypted
import io.github.gprot42.trupost.core.crypto.PgpException
import io.github.gprot42.trupost.core.crypto.PgpPublicKey
import io.github.gprot42.trupost.core.crypto.card.CardInfo
import io.github.gprot42.trupost.core.crypto.card.CardSlot
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPurpose
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeys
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

/** The job needs [accountId]'s security key: the secret key isn't on the phone. */
class NeedsSecurityKeyException(val accountId: String) : Exception("needs the security key")

/** An account whose OpenPGP secret keys are on a security key: which key, and the certificate that goes with it. */
data class SecurityKeySetup(val serial: String, val certificate: PgpPublicKey)

/** What reading a security key for set-up found. */
sealed interface SecurityKeyRead {
    data class Done(val setup: SecurityKeySetup) : SecurityKeyRead

    /** The key's certificate isn't on the phone: the person has to choose their public key file. */
    data class NeedsCertificate(val info: CardInfo) : SecurityKeyRead

    /** The key has no OpenPGP keys on it yet. */
    data object Empty : SecurityKeyRead
}

/**
 * OpenPGP keys and what is done with them. Everything happens on the phone.
 *
 * - Your own secret keys (one per account) sit in the [TokenStore], encrypted with a key held in the phone's secure
 *   hardware, and never leave the app unless you export them.
 * - Other people's public keys are plain files in the app's private storage: they are public by nature.
 */
// The one keeper of the accounts' keys, on the phone and on security keys; splitting it would spread the rules.
@Suppress("TooManyFunctions")
@Singleton
class PgpRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val tokenStore: TokenStore,
    private val accountDao: AccountDao,
    private val securityKeys: SecurityKeys,
) {
    private val dir = File(context.filesDir, "pgp-keys")
    private val _keys = MutableStateFlow<List<PgpPublicKey>?>(null)

    /** Every public key the app knows (yours included); null until first read. */
    val knownKeys: StateFlow<List<PgpPublicKey>?> = _keys.asStateFlow()

    // ---- Your own keys ----

    /** The account's own key: the one on its security key if it has one, otherwise the one on the phone. */
    suspend fun ownKey(accountId: String): PgpPublicKey? = securityKey(accountId)?.certificate ?: phoneKey(accountId)

    private suspend fun phoneKey(accountId: String): PgpPublicKey? =
        tokenStore.get(secretSlot(accountId))?.let { secret -> runCatching { Pgp.publicFromSecret(secret) }.getOrNull() }

    // ---- Security keys ----

    /** The account's security key, if one is set up. */
    suspend fun securityKey(accountId: String): SecurityKeySetup? {
        val stored = tokenStore.get(cardSlot(accountId)) ?: return null
        val serial = stored.substringBefore('\n')
        val certificate = Pgp.readPublicKeys(stored.substringAfter('\n').toByteArray()).firstOrNull() ?: return null
        return SecurityKeySetup(serial, certificate)
    }

    /**
     * Reads the key held to the phone (no PIN needed) and looks for its certificate among the public keys already
     * on the phone. If none matches, the result carries what was read, for [finishSecurityKey] with the person's
     * public key file.
     */
    suspend fun setUpSecurityKey(account: Account): SecurityKeyRead {
        val known = all().map { it.key.armored.toByteArray() }
        val info = securityKeys.use(SecurityKeyPurpose.SET_UP, needsPin = false, accept = { true }) { _, info, _ -> info }
        // A card holding version 6 keys has no fingerprints (they don't fit), but does have the public keys.
        if (info.fingerprints.isEmpty() && info.publicKeys.isEmpty()) return SecurityKeyRead.Empty
        return finishSecurityKey(account, info, known)?.let(SecurityKeyRead::Done) ?: SecurityKeyRead.NeedsCertificate(info)
    }

    /** Pairs the key read earlier with the certificate in [certificates]; null if none of them is the key's. */
    suspend fun finishSecurityKey(account: Account, info: CardInfo, certificates: List<ByteArray>): SecurityKeySetup? {
        val certificate = certificates.firstNotNullOfOrNull { Pgp.certificateForCard(info, it) } ?: return null
        val setup = SecurityKeySetup(info.serial, certificate)
        tokenStore.put(cardSlot(account.id.value), setup.serial + "\n" + certificate.armored)
        importPublic(certificate.armored.toByteArray())
        MailLog.i(TAG, "security key set up")
        return setup
    }

    /** Each account's security key (serial and public certificate; nothing secret), for the settings backup. */
    suspend fun exportSecurityKeys(): Map<String, String> =
        accountDao.getAll().mapNotNull { a -> tokenStore.get(cardSlot(a.id))?.let { a.id to it } }.toMap()

    /** Puts back a security key recorded by [exportSecurityKeys]; ignored if it doesn't read as one. */
    suspend fun restoreSecurityKey(accountId: String, stored: String) {
        val certificate = Pgp.readPublicKeys(stored.substringAfter('\n').toByteArray()).firstOrNull() ?: return
        tokenStore.put(cardSlot(accountId), stored)
        importPublic(certificate.armored.toByteArray())
    }

    /** The account goes back to the key on the phone, if it has one. The security key itself is untouched. */
    suspend fun stopUsingSecurityKey(accountId: String) = tokenStore.remove(cardSlot(accountId))

    /** Opens a message with the account's security key, asking for the PIN and the key. */
    suspend fun decryptWithSecurityKey(accountId: String, data: ByteArray, purpose: SecurityKeyPurpose): PgpDecrypted {
        val setup = securityKey(accountId) ?: throw PgpException.NoMatchingKey(emptyList())
        val verifiers = all().map { it.key.armored }
        return securityKeys.use(purpose, needsPin = true, accept = { Pgp.cardCanDecrypt(it, setup.certificate.armored) }) { card, info, pin ->
            card.verifyPin(checkNotNull(pin), CardSlot.DECRYPT)
            Pgp.decryptWithCard(data, Pgp.cardKey(setup.certificate.armored, info, card), verifiers)
        }
    }

    /**
     * Like [encryptFor], signed by the account's security key. [beforeSigning] runs first with the key connected
     * and unlocked for decrypting, so a draft kept encrypted can be opened in the same tap.
     */
    suspend fun encryptWithSecurityKey(
        accountId: String,
        recipients: List<String>,
        content: suspend (decrypt: (ByteArray) -> ByteArray) -> ByteArray,
    ): String {
        val setup = securityKey(accountId) ?: throw NeedsSecurityKeyException(accountId)
        val keys = recipientKeys(recipients) + setup.certificate.armored
        val verifiers = all().map { it.key.armored }
        return securityKeys.use(SecurityKeyPurpose.SEND, needsPin = true, accept = { Pgp.cardCanSign(it, setup.certificate.armored) }) { card, info, pin ->
            val key = Pgp.cardKey(setup.certificate.armored, info, card)
            val plain = content { sealed ->
                card.verifyPin(checkNotNull(pin), CardSlot.DECRYPT)
                Pgp.decryptWithCard(sealed, key, verifiers).plain
            }
            card.verifyPin(checkNotNull(pin), CardSlot.SIGN)
            Pgp.encryptSignedByCard(plain, keys.distinct(), key).toString(Charsets.US_ASCII)
        }
    }

    /** True if [data] is encrypted to a key on one of the accounts' security keys; that account, if so. */
    suspend fun securityKeyAccountFor(data: ByteArray): String? {
        val recipients = runCatching { Pgp.recipientKeyIds(data) }.getOrDefault(emptyList()).toSet()
        return accountDao.getAll().firstOrNull { a ->
            val ids = securityKey(a.id)?.let { Pgp.keyIds(it.certificate.armored) }.orEmpty()
            ids.any { it in recipients } || (0L in recipients && ids.isNotEmpty())
        }?.id
    }

    private fun cardSlot(accountId: String) = "pgp-card:$accountId"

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
    private class Stored(val key: PgpPublicKey, val automatic: Boolean, val seenAtMillis: Long, addresses: Set<String>) {
        /**
         * Whose key this is. A key can list any address it likes, so one that arrived by itself only counts for the
         * address whose mail brought it; one you saved counts for every address on it.
         */
        val belongsTo: Set<String> = if (automatic) addresses else key.info.emails.toSet()
    }

    private var stored: List<Stored>? = null

    /** Adds every public key found in [data]; returns them (empty if it held none). A newer copy replaces an older one. */
    suspend fun importPublic(data: ByteArray): List<PgpPublicKey> = withContext(Dispatchers.IO) {
        val found = Pgp.readPublicKeys(data)
        if (found.isNotEmpty()) {
            dir.mkdirs()
            found.forEach {
                File(dir, "${it.info.fingerprint}$MANUAL").writeText(it.armored)
                File(dir, "${it.info.fingerprint}$AUTOMATIC").delete()
                addressFile(it.info.fingerprint).delete()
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
            usable.forEach {
                addressFile(it.info.fingerprint).writeText((learnedFor(it) + a).joinToString("\n"))
                File(dir, "${it.info.fingerprint}$AUTOMATIC").writeText(it.armored)
            }
            reload()
        }
        usable.size
    }

    private fun addressFile(fingerprint: String) = File(dir, "$fingerprint$ADDRESSES")

    /** The addresses an automatic key arrived from. Older versions didn't note it: then only a key with one address is sure. */
    private fun learnedFor(key: PgpPublicKey): Set<String> {
        val noted = addressFile(key.info.fingerprint)
        if (noted.exists()) return noted.readLines().filter { it.isNotBlank() }.toSet()
        return if (File(dir, "${key.info.fingerprint}$AUTOMATIC").exists()) setOfNotNull(key.info.emails.distinct().singleOrNull()) else emptySet()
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
        addressFile(name).delete()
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
            runCatching { Pgp.readPublicKeys(f.readBytes()) }.getOrDefault(emptyList())
                .map { Stored(it, automatic, f.lastModified(), if (automatic) learnedFor(it) else emptySet()) }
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
        val theirs = all().filter { it.key.info.canEncrypt && a in it.belongsTo }
        val saved = theirs.filterNot { it.automatic }
        if (saved.isNotEmpty()) return saved.map { it.key }
        return listOfNotNull(theirs.maxByOrNull { it.seenAtMillis }?.key)
    }

    /** The name on the key with [fingerprint] if it is known to be [address]'s key; null if it is someone else's. */
    suspend fun signerName(fingerprint: String, address: String): String? {
        val a = address.trim().lowercase()
        val key = all().firstOrNull { it.key.info.fingerprint == fingerprint && a in it.belongsTo }?.key ?: return null
        return key.info.userIds.firstOrNull { a in it.lowercase() } ?: a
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
        // Signing needs the security key in hand, which only the screen can ask for.
        if (securityKey(accountId) != null) throw NeedsSecurityKeyException(accountId)
        val secret = tokenStore.get(secretSlot(accountId)) ?: throw MissingPgpKeyException(listOf("yourself"))
        val keys = recipientKeys(recipients) + Pgp.publicFromSecret(secret).armored
        Pgp.encrypt(content, keys.distinct(), signWithSecretArmored = secret).toString(Charsets.US_ASCII)
    }

    /** Every recipient's key, or [MissingPgpKeyException] naming those without one. */
    private suspend fun recipientKeys(recipients: List<String>): List<String> {
        val missing = missingKeys(recipients)
        if (missing.isNotEmpty()) throw MissingPgpKeyException(missing)
        return recipients.flatMap { keysFor(it) }.map { it.armored }
    }

    /** Decrypts with whichever of your keys fits, and checks the signature against the keys you know. */
    suspend fun decrypt(data: ByteArray): PgpDecrypted = withContext(Dispatchers.Default) {
        val secrets = accountDao.getAll().mapNotNull { tokenStore.get(secretSlot(it.id)) }
        try {
            if (secrets.isEmpty()) throw PgpException.NoMatchingKey(emptyList())
            Pgp.decrypt(data, secrets, all().map { it.key.armored })
        } catch (e: PgpException.NoMatchingKey) {
            // Not for a key on the phone: perhaps for one on a security key, which only the screen can ask for.
            throw securityKeyAccountFor(data)?.let(::NeedsSecurityKeyException) ?: e
        }
    }

    suspend fun hasAnyOwnKey(): Boolean =
        accountDao.getAll().any { tokenStore.get(secretSlot(it.id)) != null || tokenStore.get(cardSlot(it.id)) != null }

    private fun secretSlot(accountId: String) = "pgp-secret:$accountId"

    private companion object {
        const val TAG = "Pgp"

        /** File name endings. An automatic key's name also ends in the manual ending, so one listing finds both. */
        const val MANUAL = ".asc"
        const val AUTOMATIC = ".auto.asc"

        /** Beside an automatic key: the addresses whose mail brought it, one per line. */
        const val ADDRESSES = ".auto.from"
    }
}
