package io.github.gprot42.trupost.core.crypto

/** What we know about one OpenPGP key. */
data class PgpKeyInfo(
    /** Upper-case hex of the primary key, no spaces. */
    val fingerprint: String,
    /** Primary key id. */
    val keyId: Long,
    val userIds: List<String>,
    /** Lower-case addresses pulled out of the user IDs. */
    val emails: List<String>,
    val createdAtMillis: Long,
    /** Has a usable (not revoked or expired) encryption key or subkey. */
    val canEncrypt: Boolean,
    val isSecret: Boolean,
    /**
     * Has a usable post-quantum encryption subkey (ML-KEM with an elliptic curve), which is then the one mail is
     * encrypted to: such mail stays secret even from someone who stores it until quantum computers exist.
     */
    val postQuantum: Boolean = false,
)

data class PgpPublicKey(val info: PgpKeyInfo, val armored: String)

/** A key pair we hold. The secret key is armored without a passphrase: the app encrypts it at rest itself. */
data class PgpGeneratedKey(val secretArmored: String, val publicArmored: String, val info: PgpKeyInfo)

sealed interface PgpSignature {
    data object None : PgpSignature

    /** [fingerprint] is the signer's primary key, as in [PgpKeyInfo.fingerprint]. */
    data class Good(val fingerprint: String, val userId: String?) : PgpSignature

    /** Signed, but we don't have that public key. */
    data class UnknownKey(val keyIdHex: String) : PgpSignature

    data object Bad : PgpSignature
}

class PgpDecrypted(val plain: ByteArray, val signature: PgpSignature)

sealed class PgpException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Not encrypted to any of our keys. [keyIdsHex] are the keys it was encrypted to. */
    class NoMatchingKey(val keyIdsHex: List<String>) : PgpException("Not encrypted to any of our keys")

    /** Not OpenPGP, corrupt, without integrity protection, or the integrity check failed. */
    class Malformed(message: String, cause: Throwable? = null) : PgpException(message, cause)

    class WrongPassphrase : PgpException("Wrong passphrase")

    /** The key can't do what was asked, e.g. a recipient key with no valid encryption subkey. */
    class UnusableKey(message: String, cause: Throwable? = null) : PgpException(message, cause)
}
