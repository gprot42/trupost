package io.github.gprot42.trupost.core.crypto

import io.github.gprot42.trupost.core.crypto.card.CardInfo
import io.github.gprot42.trupost.core.crypto.card.CardSlot
import org.bouncycastle.bcpg.ECPublicBCPGKey
import org.bouncycastle.bcpg.OctetArrayBCPGKey
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.RSAPublicBCPGKey
import org.bouncycastle.bcpg.sig.KeyFlags
import org.bouncycastle.openpgp.PGPKeyRing
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import java.io.ByteArrayInputStream

/** Reading, describing and making keys. A "ring" is one primary key with its user IDs and subkeys. */
@Suppress("TooManyFunctions") // small questions about one key ring, kept together so the rules for choosing a key are in one place
internal object PgpKeys {
    val fingerprints = BcKeyFingerprintCalculator()

    const val ENCRYPT = KeyFlags.ENCRYPT_COMMS or KeyFlags.ENCRYPT_STORAGE
    private val emailInBrackets = Regex("<([^<>\\s]+@[^<>\\s]+)>")
    private val bareEmail = Regex("[^<>\\s]+@[^<>\\s]+")

    // ---- reading ----

    /** Public keys in the data; a secret key counts as its public part. Unreadable input gives nothing. */
    fun publicRings(data: ByteArray): List<PGPPublicKeyRing> = rings(data).mapNotNull {
        when (it) {
            is PGPPublicKeyRing -> it
            is PGPSecretKeyRing -> it.toCertificate()
            else -> null
        }
    }

    fun secretRings(data: ByteArray): List<PGPSecretKeyRing> = rings(data).filterIsInstance<PGPSecretKeyRing>()

    /** The first secret key in the text, or the given failure when there is none. */
    fun secretRing(armored: String, failure: (String, Throwable?) -> PgpException): PGPSecretKeyRing =
        secretRings(armored.toByteArray()).firstOrNull() ?: throw failure("No readable secret key", null)

    /**
     * Armored input is cut into its blocks first: the armor reader stops at the end of the first block, and
     * key files made by concatenating exports hold several.
     */
    private fun rings(data: ByteArray): List<PGPKeyRing> {
        val text = String(data, Charsets.ISO_8859_1)
        val blocks = PgpArmor.blocks(text, PgpArmor.PUBLIC_KEY) + PgpArmor.blocks(text, PgpArmor.PRIVATE_KEY)
        val inputs = if (blocks.isEmpty()) listOf(data) else blocks.map { it.toByteArray(Charsets.ISO_8859_1) }
        return inputs.flatMap(::ringsIn)
    }

    @Suppress("TooGenericExceptionCaught") // Bouncy Castle throws all kinds of runtime exceptions on corrupt input
    private fun ringsIn(data: ByteArray): List<PGPKeyRing> {
        val found = ArrayList<PGPKeyRing>()
        try {
            val factory = PGPObjectFactory(PGPUtil.getDecoderStream(ByteArrayInputStream(data)), fingerprints)
            while (true) {
                val next = factory.nextObject() ?: break
                if (next is PGPKeyRing) found += next
            }
        } catch (ignored: Exception) {
            // Keep the keys read before the damage.
        }
        return found
    }

    // ---- describing ----

    fun public(ring: PGPPublicKeyRing): PgpPublicKey =
        PgpPublicKey(info(ring, isSecret = false), String(PgpArmor.write(ring::encode), Charsets.US_ASCII))

    fun info(ring: PGPPublicKeyRing, isSecret: Boolean): PgpKeyInfo {
        val primary = ring.publicKey
        val userIds = userIds(primary)
        return PgpKeyInfo(
            fingerprint = fingerprint(primary),
            keyId = primary.keyID,
            userIds = userIds,
            emails = userIds.mapNotNull(::emailIn).distinct(),
            createdAtMillis = primary.creationTime.time,
            canEncrypt = encryptionKey(ring) != null,
            postQuantum = postQuantumKey(ring) != null,
            isSecret = isSecret,
        )
    }

    fun fingerprint(key: PGPPublicKey): String = key.fingerprint.joinToString("") { "%02X".format(it) }

    /** Decoded leniently: old keys carry Latin-1 names, and one bad byte shouldn't hide the key. */
    fun userIds(key: PGPPublicKey): List<String> = key.rawUserIDs.asSequence().map { String(it, Charsets.UTF_8) }.toList()

    private fun emailIn(userId: String): String? {
        val address = emailInBrackets.find(userId)?.groupValues?.get(1) ?: userId.trim().takeIf(bareEmail::matches)
        return address?.lowercase()
    }

    // ---- choosing a key for a job ----

    /**
     * The key in the ring to encrypt to, if any: one that may encrypt and is neither revoked nor expired. A
     * post-quantum key is chosen over any other, as OpenPGP's post-quantum extension asks; otherwise the newest.
     */
    fun encryptionKey(ring: PGPPublicKeyRing): PGPPublicKey? = postQuantumKey(ring) ?: encryptionKeys(ring).maxByOrNull { it.creationTime }

    /** The newest usable post-quantum encryption key in the ring, if it has one. */
    fun postQuantumKey(ring: PGPPublicKeyRing): PGPPublicKey? =
        encryptionKeys(ring).filter { isPostQuantum(it.algorithm) }.maxByOrNull { it.creationTime }

    fun isPostQuantum(algorithm: Int): Boolean =
        algorithm == PublicKeyAlgorithmTags.MLKEM768_X25519 || algorithm == PublicKeyAlgorithmTags.MLKEM1024_X448

    private fun encryptionKeys(ring: PGPPublicKeyRing): Sequence<PGPPublicKey> {
        val primary = ring.publicKey
        if (!isLive(primary)) return emptySequence()
        return ring.publicKeys.asSequence().filter { it.isEncryptionKey && isLive(it) && allows(primary, it, ENCRYPT) }
    }

    /** The first key we hold the private half of that may sign: normally the primary. */
    fun signingKey(ring: PGPSecretKeyRing): PGPSecretKey? {
        val primary = ring.publicKey
        if (!isLive(primary)) return null
        return ring.secretKeys.asSequence().firstOrNull {
            it.isSigningKey && !it.isPrivateKeyEmpty && isLive(it.publicKey) && allows(primary, it.publicKey, KeyFlags.SIGN_DATA)
        }
    }

    /** The key in [ring] that sits in the card's decryption slot, if the ring holds it. */
    fun cardDecryptionKey(ring: PGPPublicKeyRing, info: CardInfo): PGPPublicKey? = cardKey(ring, info, CardSlot.DECRYPT)?.takeIf { it.isEncryptionKey }

    /** The key in [ring] that sits in the card's signing slot, if the ring holds it. */
    fun cardSigningKey(ring: PGPPublicKeyRing, info: CardInfo): PGPPublicKey? = cardKey(ring, info, CardSlot.SIGN)

    /**
     * By fingerprint where the card holds one that fits (version 4 keys), otherwise by the public key itself, which
     * also finds version 6 keys: their 32-byte fingerprints don't fit on a card.
     */
    private fun cardKey(ring: PGPPublicKeyRing, info: CardInfo, slot: CardSlot): PGPPublicKey? {
        val keys = ring.publicKeys.asSequence().toList()
        info.fingerprints[slot]?.let { fp -> keys.firstOrNull { fingerprint(it) == fp }?.let { return it } }
        val material = info.publicKeys[slot]?.let(::normalised) ?: return null
        return keys.firstOrNull { key -> keyMaterial(key)?.contentEquals(material) == true }
    }

    /** The key as a card would give it: an RSA modulus or a curve point, without OpenPGP's prefixes. */
    private fun keyMaterial(key: PGPPublicKey): ByteArray? = when (val k = key.publicKeyPacket.key) {
        is RSAPublicBCPGKey -> normalised(k.modulus.toByteArray())
        is ECPublicBCPGKey -> normalised(k.encodedPoint.toByteArray())
        is OctetArrayBCPGKey -> k.key
        else -> null
    }

    /** No leading zero byte, and no 0x40 marker on a Curve25519 point in the older format. */
    private fun normalised(bytes: ByteArray): ByteArray {
        val unsigned = if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        val native = unsigned.size == CURVE25519_PREFIXED && unsigned[0] == NATIVE_PREFIX
        return if (native) unsigned.copyOfRange(1, unsigned.size) else unsigned
    }

    private const val CURVE25519_PREFIXED = 33
    private const val NATIVE_PREFIX: Byte = 0x40

    /** The key a signature names, with its ring, if we have it and it is entitled to sign for that ring. */
    fun verificationKey(rings: List<PGPPublicKeyRing>, keyId: Long): Pair<PGPPublicKeyRing, PGPPublicKey>? =
        rings.firstNotNullOfOrNull { ring ->
            val primary = ring.publicKey
            val key = ring.getPublicKey(keyId)
            val usable = key != null && !primary.hasRevocation() && !key.hasRevocation() && allows(primary, key, KeyFlags.SIGN_DATA)
            if (usable) ring to key else null
        }

    private fun isLive(key: PGPPublicKey): Boolean {
        val validSeconds = key.validSeconds
        val expired = validSeconds > 0 && key.creationTime.time + validSeconds * 1000 < System.currentTimeMillis()
        return !key.hasRevocation() && !expired
    }

    /** Keys that don't say what they are for (old ones) may do whatever their algorithm can. */
    private fun allows(primary: PGPPublicKey, key: PGPPublicKey, flags: Int): Boolean {
        val declared = keyFlags(primary, key) ?: return false
        return declared == 0 || declared and flags != 0
    }

    /**
     * The uses the owner gave this key, 0 if unstated, null if the key isn't theirs at all. A subkey counts
     * only with a binding signature from the primary that verifies: anyone can staple their own subkey onto
     * somebody's public key, hoping mail gets encrypted to it.
     */
    private fun keyFlags(primary: PGPPublicKey, key: PGPPublicKey): Int? {
        val own = key.getSignaturesForKeyID(primary.keyID).asSequence().toList()
        if (key.keyID == primary.keyID) {
            val selfSignatures = own.filter { it.isCertification || it.signatureType == PGPSignature.DIRECT_KEY }
            return selfSignatures.maxByOrNull { it.creationTime }?.hashedSubPackets?.keyFlags ?: 0
        }
        val bindings = own.filter { it.signatureType == PGPSignature.SUBKEY_BINDING && bindingVerifies(it, primary, key) }
        val newest = bindings.maxByOrNull { it.creationTime } ?: return null
        return newest.hashedSubPackets?.keyFlags ?: 0
    }

    private fun bindingVerifies(signature: PGPSignature, primary: PGPPublicKey, subkey: PGPPublicKey): Boolean = runCatching {
        signature.init(BcPGPContentVerifierBuilderProvider(), primary)
        signature.verifyCertification(primary, subkey)
    }.getOrDefault(false)
}
