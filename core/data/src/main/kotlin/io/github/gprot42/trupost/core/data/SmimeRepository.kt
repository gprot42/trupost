package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPurpose

import android.content.Context
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.Smime
import io.github.gprot42.trupost.core.crypto.SmimeCert
import io.github.gprot42.trupost.core.crypto.SmimeException
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.mime.SmimeMime
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.security.TokenStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyStore
import java.security.cert.CertPathBuilder
import java.security.cert.CertStore
import java.security.cert.CertificateFactory
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/**
 * S/MIME certificates and what is done with them, all on the phone.
 *
 * - Your own certificate with its private key (a .p12 file from your organisation or a certificate authority) is
 *   kept in the [TokenStore], encrypted with a key held in the phone's secure hardware.
 * - Other people's certificates are collected from the signed mail they send. One is kept only if it was issued
 *   by an authority this phone trusts and names the address the mail came from.
 */
@Singleton
class SmimeRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val tokenStore: TokenStore,
    private val accountDao: AccountDao,
) {
    private val dir = File(context.filesDir, "smime-certs")

    private class Identity(val pkcs12: ByteArray, val password: CharArray)

    // ---- Your own certificate ----

    private suspend fun identity(accountId: String): Identity? {
        val stored = tokenStore.get(slot(accountId)) ?: return null
        val p12 = runCatching { Base64.getDecoder().decode(stored.substringBefore('\n')) }.getOrNull() ?: return null
        return Identity(p12, stored.substringAfter('\n', "").toCharArray())
    }

    suspend fun ownCertificate(accountId: String): SmimeCert? =
        identity(accountId)?.let { id -> runCatching { Smime.identity(id.pkcs12, id.password) }.getOrNull() }

    /** Takes a .p12/.pfx file. Throws [SmimeException.WrongPassword] or [SmimeException.Malformed]. */
    suspend fun importIdentity(account: Account, pkcs12: ByteArray, password: CharArray): SmimeCert = withContext(Dispatchers.Default) {
        val cert = Smime.identity(pkcs12, password)
        tokenStore.put(slot(account.id.value), Base64.getEncoder().encodeToString(pkcs12) + "\n" + String(password))
        // Your own certificate is one you can encrypt to (your sent mail), whoever issued it.
        save(cert)
        MailLog.i(TAG, "certificate added")
        cert
    }

    suspend fun removeOwn(accountId: String) = tokenStore.remove(slot(accountId))

    // ---- Other people's certificates ----

    /**
     * Looks through the certificates that came with a signed message from [fromAddress] and keeps the sender's,
     * if it names that address, can be encrypted to, is in date, and chains to an authority the phone trusts.
     * Returns the certificate kept, or null.
     */
    suspend fun learn(certificates: List<SmimeCert>, fromAddress: String): SmimeCert? = withContext(Dispatchers.IO) {
        val from = fromAddress.trim().lowercase()
        val theirs = certificates.firstOrNull { from in it.info.emails && !it.info.isCa } ?: return@withContext null
        if (!usable(theirs) || !trusted(theirs, certificates)) return@withContext null
        save(theirs)
        theirs
    }

    /** True if [cert] names [address] and was issued by an authority the phone trusts ([others] may hold the chain). */
    suspend fun vouchedFor(cert: SmimeCert, others: List<SmimeCert>, address: String): Boolean = withContext(Dispatchers.IO) {
        address.trim().lowercase() in cert.info.emails && inDate(cert) && trusted(cert, others)
    }

    suspend fun certificateFor(address: String): SmimeCert? = withContext(Dispatchers.IO) {
        val a = address.trim().lowercase()
        all().filter { a in it.info.emails && usable(it) }.maxByOrNull { it.info.notBeforeMillis }
    }

    suspend fun missing(addresses: List<String>): List<String> = addresses.filter { certificateFor(it) == null }

    private fun usable(cert: SmimeCert) = cert.info.canEncrypt && inDate(cert)

    private fun inDate(cert: SmimeCert): Boolean = System.currentTimeMillis() in cert.info.notBeforeMillis..cert.info.notAfterMillis

    // ---- Backup ----

    /** Every collected certificate (DER). */
    suspend fun exportCertificates(): List<ByteArray> = withContext(Dispatchers.IO) { all().map { it.der } }

    suspend fun restoreCertificates(der: List<ByteArray>) = withContext(Dispatchers.IO) {
        der.flatMap { runCatching { Smime.readCertificates(it) }.getOrDefault(emptyList()) }.forEach(::save)
    }

    /** Own identities by account, exactly as stored (the .p12 and its password): only for an encrypted backup. */
    suspend fun exportOwnIdentities(): Map<String, String> =
        accountDao.getAll().mapNotNull { a -> tokenStore.get(slot(a.id))?.let { a.id to it } }.toMap()

    suspend fun restoreOwnIdentity(accountId: String, stored: String) = tokenStore.put(slot(accountId), stored)

    private fun save(cert: SmimeCert) {
        dir.mkdirs()
        // The name is hex digits only, so it can't point outside the folder.
        File(dir, cert.info.fingerprintSha256.filter { it.isLetterOrDigit() } + ".cer").writeBytes(cert.der)
    }

    private fun all(): List<SmimeCert> = dir.listFiles { f -> f.extension == "cer" }.orEmpty()
        .flatMap { f -> runCatching { Smime.readCertificates(f.readBytes()) }.getOrDefault(emptyList()) }

    /** Builds a chain from [cert] to one of the phone's trusted authorities, using [others] as intermediates. */
    private fun trusted(cert: SmimeCert, others: List<SmimeCert>): Boolean = runCatching {
        val factory = CertificateFactory.getInstance("X.509")
        fun x509(c: SmimeCert) = factory.generateCertificate(ByteArrayInputStream(c.der)) as X509Certificate
        val anchors = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val target = X509CertSelector().apply { certificate = x509(cert) }
        val params = PKIXBuilderParameters(anchors, target).apply {
            addCertStore(CertStore.getInstance("Collection", CollectionCertStoreParameters((others + cert).map(::x509))))
            // No online revocation lookups: they would tell the certificate authority whose mail you are reading.
            isRevocationEnabled = false
            date = Date()
        }
        CertPathBuilder.getInstance("PKIX").build(params)
        true
    }.onFailure { MailLog.i(TAG, "certificate not vouched for: ${it.javaClass.simpleName}") }.getOrDefault(false)

    // ---- Using them ----

    /** Kept-encrypted form of a draft's text: readable only with your own certificate. Null without one. */
    suspend fun sealToSelf(accountId: String, text: String): String? = withContext(Dispatchers.Default) {
        val own = ownCertificate(accountId) ?: return@withContext null
        val enveloped = Smime.encrypt(text.toByteArray(Charsets.UTF_8), listOf(own.der))
        "$PEM_BEGIN\n" + Base64.getMimeEncoder().encodeToString(enveloped) + "\n$PEM_END"
    }

    fun isSealed(text: String): Boolean = text.trimStart().startsWith(PEM_BEGIN)

    suspend fun openSealed(text: String): String? {
        val der = runCatching {
            Base64.getMimeDecoder().decode(text.substringAfter(PEM_BEGIN).substringBefore(PEM_END).trim())
        }.getOrNull() ?: return null
        return runCatching { decrypt(der).toString(Charsets.UTF_8) }.getOrNull()
    }

    /**
     * Signs [content] (a MIME entity) with your certificate, then encrypts the signed result to every recipient
     * and to yourself. Returns the encrypted data in base64. Throws [MissingPgpKeyException] naming anyone
     * without a certificate.
     */
    suspend fun sealFor(accountId: String, recipients: List<String>, content: ByteArray): String = withContext(Dispatchers.Default) {
        val id = identity(accountId) ?: throw MissingPgpKeyException(listOf("yourself"))
        val lacking = missing(recipients)
        if (lacking.isNotEmpty()) throw MissingPgpKeyException(lacking)
        val exact = SmimeMime.canonical(content)
        val signed = SmimeMime.signedEntity(exact, Smime.signDetached(exact, id.pkcs12, id.password))
        val certs = recipients.mapNotNull { certificateFor(it)?.der } + Smime.identity(id.pkcs12, id.password).der
        Base64.getEncoder().encodeToString(Smime.encrypt(signed, certs.distinctBy { it.contentHashCode() }))
    }

    /** Decrypts with whichever of your certificates fits. */
    suspend fun decrypt(enveloped: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        val identities = accountDao.getAll().mapNotNull { identity(it.id) }
        if (identities.isEmpty()) throw SmimeException.NoMatchingKey()
        for (id in identities) {
            try {
                return@withContext Smime.decrypt(enveloped, id.pkcs12, id.password)
            } catch (e: SmimeException.NoMatchingKey) {
                MailLog.d(TAG, "not for this certificate: ${e.message}")
            }
        }
        throw SmimeException.NoMatchingKey()
    }

    suspend fun hasAnyOwn(): Boolean = accountDao.getAll().any { tokenStore.get(slot(it.id)) != null }

    private fun slot(accountId: String) = "smime-p12:$accountId"

    private companion object {
        const val TAG = "Smime"
        const val PEM_BEGIN = "-----BEGIN PKCS7-----"
        const val PEM_END = "-----END PKCS7-----"
    }
}

/** Which of the two standards a message is (to be) encrypted with. */
enum class CryptoMethod { PGP, SMIME }

/**
 * One front for both kinds of encryption, so writing and sending mail doesn't care which is used. OpenPGP is
 * preferred when both would work; S/MIME is used when it is the one every recipient can read.
 */
@Singleton
class MailCrypto @Inject constructor(
    private val pgp: PgpRepository,
    private val smime: SmimeRepository,
) {
    /** The account can encrypt at all: it has an OpenPGP key or an S/MIME certificate. */
    suspend fun canEncrypt(accountId: String): Boolean = pgp.ownKey(accountId) != null || smime.ownCertificate(accountId) != null

    /**
     * How mail from this account to [recipients] can be encrypted, or null if it can't: then [missing] says for
     * whom there is neither a key nor a certificate.
     */
    suspend fun methodFor(accountId: String, recipients: List<String>): CryptoMethod? = when {
        pgp.ownKey(accountId) != null && pgp.missingKeys(recipients).isEmpty() -> CryptoMethod.PGP
        smime.ownCertificate(accountId) != null && smime.missing(recipients).isEmpty() -> CryptoMethod.SMIME
        else -> null
    }

    suspend fun missing(recipients: List<String>): List<String> {
        val noKey = pgp.missingKeys(recipients).toSet()
        return smime.missing(recipients).filter { it in noKey }
    }

    /**
     * A draft with its formatting, kept encrypted as one; null if the account can't encrypt. The formatted version
     * holds the whole text, so it must never be stored beside the sealed one.
     */
    suspend fun sealDraft(accountId: String, text: String, html: String?): String? = sealDraft(accountId, SealedDraft.join(text, html))

    /** A draft's text kept encrypted to yourself; that form is also what marks the draft as one to send encrypted. */
    suspend fun sealDraft(accountId: String, text: String): String? = pgp.encryptToSelf(accountId, text) ?: smime.sealToSelf(accountId, text)

    fun isSealed(text: String): Boolean = text.trimStart().startsWith(PGP_BEGIN) || smime.isSealed(text)

    /**
     * The text of a draft kept encrypted, or null if it can't be opened. With [withSecurityKey], a draft encrypted to
     * a security key asks for it (only from a screen the person is looking at); otherwise such a draft gives null.
     */
    suspend fun openDraft(text: String, withSecurityKey: Boolean = false): String? {
        if (smime.isSealed(text)) return smime.openSealed(text)
        val data = text.toByteArray()
        return try {
            pgp.decrypt(data).plain.toString(Charsets.UTF_8)
        } catch (e: NeedsSecurityKeyException) {
            if (!withSecurityKey) return null
            runCatching { pgp.decryptWithSecurityKey(e.accountId, data, SecurityKeyPurpose.OPEN_DRAFT).plain.toString(Charsets.UTF_8) }.getOrNull()
        } catch (e: io.github.gprot42.trupost.core.crypto.PgpException) {
            MailLog.w("MailCrypto", "couldn't open the encrypted draft", e)
            null
        }
    }

    private companion object {
        const val PGP_BEGIN = "-----BEGIN PGP MESSAGE-----"
    }
}
