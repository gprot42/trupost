package io.github.gprot42.trupost.core.crypto

import io.github.gprot42.trupost.core.crypto.card.CardInfo
import io.github.gprot42.trupost.core.crypto.card.CardKey
import io.github.gprot42.trupost.core.crypto.card.OpenPgpCard

/**
 * OpenPGP for mail: key generation, encryption and decryption. Uses only Bouncy Castle's lightweight API,
 * because Android's built-in "BC" provider is a stripped copy that lacks what OpenPGP needs.
 * Everything here blocks; key generation takes seconds.
 */
@Suppress("TooManyFunctions") // the one doorway into OpenPGP; each function is a line or two
object Pgp {
    fun generate(name: String?, email: String): PgpGeneratedKey {
        val address = email.trim()
        val userId = if (name.isNullOrBlank()) "<$address>" else "${name.trim()} <$address>"
        return PgpSecretKeys.generated(PgpSecretKeys.generate(userId))
    }

    /**
     * Every public key in the data (armored or binary; a key file may hold several). Secret-key input yields
     * its public part. Unreadable input gives an empty list.
     */
    fun readPublicKeys(data: ByteArray): List<PgpPublicKey> =
        PgpKeys.publicRings(data).mapNotNull { ring -> runCatching { PgpKeys.public(ring) }.getOrNull() }

    fun publicFromSecret(secretArmored: String): PgpPublicKey =
        PgpKeys.public(PgpKeys.secretRing(secretArmored, PgpException::Malformed).toCertificate())

    /**
     * Takes a secret key exported elsewhere, protected by [passphrase] or not, and returns it without one.
     * Throws [PgpException.WrongPassphrase] when the passphrase doesn't open it.
     */
    fun importSecret(armored: String, passphrase: CharArray?): PgpGeneratedKey {
        val ring = PgpKeys.secretRing(armored, PgpException::Malformed)
        return PgpSecretKeys.generated(PgpSecretKeys.withoutPassphrase(ring, passphrase))
    }

    /**
     * The same secret key with a post-quantum encryption subkey added (see [PgpKeyInfo.postQuantum]). Its public
     * half has changed, so it needs sharing again; mail encrypted to the key before still opens.
     */
    fun addPostQuantum(secretArmored: String): PgpGeneratedKey =
        PgpSecretKeys.generated(PgpSecretKeys.withPostQuantum(PgpKeys.secretRing(secretArmored, PgpException::Malformed)))

    /**
     * A copy of an unprotected secret key locked with [passphrase], for a backup. [importSecret] with the same
     * passphrase turns it back.
     */
    fun exportSecret(secretArmored: String, passphrase: CharArray): String {
        val ring = PgpKeys.secretRing(secretArmored, PgpException::Malformed)
        return String(PgpArmor.write(PgpSecretKeys.withPassphrase(ring, passphrase)::encode), Charsets.US_ASCII)
    }

    /**
     * The key as Autocrypt carries it in a mail header: the binary public key in base64, no armour.
     * [readPublicKeys] reads it back after base64-decoding.
     */
    fun autocryptKeydata(publicArmored: String): String {
        val ring = PgpKeys.publicRings(publicArmored.toByteArray()).firstOrNull() ?: throw PgpException.Malformed("not a public key")
        return java.util.Base64.getEncoder().encodeToString(ring.encoded)
    }

    /** Armored message that each recipient can read; signed first when [signWithSecretArmored] is given. */
    fun encrypt(plain: ByteArray, recipientsArmored: List<String>, signWithSecretArmored: String? = null): ByteArray {
        val recipients = recipientsArmored.flatMap { armored ->
            PgpKeys.publicRings(armored.toByteArray()).ifEmpty { throw PgpException.UnusableKey("A recipient's key is unreadable") }
        }
        val signer = signWithSecretArmored?.let { PgpKeys.secretRing(it, PgpException::UnusableKey) }
        return PgpMessages.encrypt(plain, recipients, signer)
    }

    /**
     * Opens a message (armored or binary) with whichever of [secretKeysArmored] it was encrypted to, and checks
     * its signature against [verifyWithArmored]. Messages without integrity protection are refused.
     */
    fun decrypt(data: ByteArray, secretKeysArmored: List<String>, verifyWithArmored: List<String> = emptyList()): PgpDecrypted {
        val secrets = secretKeysArmored.flatMap { PgpKeys.secretRings(it.toByteArray()) }
        val verifiers = verifyWithArmored.flatMap { PgpKeys.publicRings(it.toByteArray()) }
        return PgpMessages.decrypt(data, secrets, verifiers)
    }

    // ---- Security keys (OpenPGP cards) ----

    /**
     * Of the public keys in [data], the one whose subkeys are the keys on the card, described; null if none is.
     * A key counts when the card's decryption key (or, failing that, its signing key) is one of its keys.
     */
    fun certificateForCard(info: CardInfo, data: ByteArray): PgpPublicKey? = PgpKeys.publicRings(data)
        .firstOrNull { PgpKeys.cardDecryptionKey(it, info) != null || PgpKeys.cardSigningKey(it, info) != null }
        ?.let(PgpKeys::public)

    /** True if the card holds the secret half of [publicArmored]'s encryption key. */
    fun cardCanDecrypt(info: CardInfo, publicArmored: String): Boolean =
        PgpKeys.publicRings(publicArmored.toByteArray()).any { PgpKeys.cardDecryptionKey(it, info) != null }

    /** True if the card holds a signing key that belongs to [publicArmored]. */
    fun cardCanSign(info: CardInfo, publicArmored: String): Boolean =
        PgpKeys.publicRings(publicArmored.toByteArray()).any { PgpKeys.cardSigningKey(it, info) != null }

    /** [publicArmored] paired with the connected [card]; its PIN must already be checked for what follows. */
    fun cardKey(publicArmored: String, info: CardInfo, card: OpenPgpCard): CardKey {
        val ring = PgpKeys.publicRings(publicArmored.toByteArray()).firstOrNull() ?: throw PgpException.Malformed("not a public key")
        return CardKey(ring, info, card)
    }

    /** The IDs of the keys a message was encrypted to (0 where the sender hid the recipient). */
    fun recipientKeyIds(data: ByteArray): List<Long> = PgpMessages.recipients(data)

    /** The IDs of [publicArmored]'s keys, primary and subkeys. */
    fun keyIds(publicArmored: String): Set<Long> =
        PgpKeys.publicRings(publicArmored.toByteArray()).flatMap { ring -> ring.publicKeys.asSequence().map { it.keyID }.toList() }.toSet()

    /** Like [encrypt], signed by the key on the security key. */
    fun encryptSignedByCard(plain: ByteArray, recipientsArmored: List<String>, card: CardKey): ByteArray {
        val recipients = recipientsArmored.flatMap { armored ->
            PgpKeys.publicRings(armored.toByteArray()).ifEmpty { throw PgpException.UnusableKey("A recipient's key is unreadable") }
        }
        return PgpMessages.encryptSignedByCard(plain, recipients, card)
    }

    /** Like [decrypt], with the key on the security key as well as any secret keys held on the phone. */
    fun decryptWithCard(data: ByteArray, card: CardKey, verifyWithArmored: List<String> = emptyList()): PgpDecrypted =
        PgpMessages.decrypt(data, emptyList(), verifyWithArmored.flatMap { PgpKeys.publicRings(it.toByteArray()) }, card)

    /** True if the text contains an armored OpenPGP message block. */
    fun hasArmoredMessage(text: String): Boolean = armoredMessage(text) != null

    /** The first "-----BEGIN PGP MESSAGE-----" … "-----END PGP MESSAGE-----" block, or null. */
    fun armoredMessage(text: String): String? = PgpArmor.blocks(text, PgpArmor.MESSAGE).firstOrNull()

    /** The first armored public key block in the text, or null. */
    fun armoredPublicKey(text: String): String? = PgpArmor.blocks(text, PgpArmor.PUBLIC_KEY).firstOrNull()

    /** Fingerprint formatted for people: groups of four, e.g. "ABCD 1234 …". */
    fun formatFingerprint(fingerprint: String): String =
        fingerprint.filterNot { it.isWhitespace() }.uppercase().chunked(4).joinToString(" ")
}
