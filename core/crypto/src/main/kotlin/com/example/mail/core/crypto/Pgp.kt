package com.example.mail.core.crypto

/**
 * OpenPGP for mail: key generation, encryption and decryption. Uses only Bouncy Castle's lightweight API,
 * because Android's built-in "BC" provider is a stripped copy that lacks what OpenPGP needs.
 * Everything here blocks; key generation takes seconds.
 */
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
