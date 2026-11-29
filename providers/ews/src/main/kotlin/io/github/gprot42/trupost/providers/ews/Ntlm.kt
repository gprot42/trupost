package io.github.gprot42.trupost.providers.ews

import org.bouncycastle.crypto.digests.MD4Digest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * NTLMv2 sign-in (MS-NLMP), which on-premises Exchange accepts where Basic is turned off. Only version 2: the
 * older NTLM and LM answers are trivially cracked, so they are never sent. The password itself never leaves the
 * phone; the server gets an HMAC over its challenge.
 */
object Ntlm {
    private val SIGNATURE = "NTLMSSP\u0000".toByteArray(Charsets.US_ASCII)
    private const val NEGOTIATE_FLAGS = 0xA0088205.toInt() // unicode, request target, NTLM, always sign, extended security, 128, 56
    private const val CHALLENGE_MIN = 32
    private const val AV_EOL = 0
    private const val AV_TIMESTAMP = 7
    private const val FILETIME_EPOCH_OFFSET = 116_444_736_000_000_000L
    private const val TICKS_PER_MILLI = 10_000L
    private const val HEADER_LENGTH = 64
    private const val CHALLENGE_BYTES = 8

    /** The first message: "I'd like to sign in with NTLM". */
    fun negotiate(): ByteArray = ByteBuffer.allocate(HEADER_PART).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(SIGNATURE)
        putInt(1)
        putInt(NEGOTIATE_FLAGS)
        // Empty domain and workstation.
        putLong(0)
        putLong(0)
    }.array()

    data class Challenge(val serverChallenge: ByteArray, val flags: Int, val targetInfo: ByteArray) {
        /** The server's clock (MsvAvTimestamp), when it sent it: answers use it so clock skew doesn't matter. */
        val timestamp: ByteArray? get() = avPairs()[AV_TIMESTAMP]

        private fun avPairs(): Map<Int, ByteArray> {
            val out = mutableMapOf<Int, ByteArray>()
            val b = ByteBuffer.wrap(targetInfo).order(ByteOrder.LITTLE_ENDIAN)
            while (b.remaining() >= 4) {
                val id = b.short.toInt() and 0xFFFF
                val len = b.short.toInt() and 0xFFFF
                if (id == AV_EOL || len > b.remaining()) break
                out[id] = ByteArray(len).also { b.get(it) }
            }
            return out
        }

        override fun equals(other: Any?) = other is Challenge && serverChallenge.contentEquals(other.serverChallenge) &&
            flags == other.flags && targetInfo.contentEquals(other.targetInfo)

        override fun hashCode() = serverChallenge.contentHashCode() * 31 + targetInfo.contentHashCode()
    }

    /** The server's second message. */
    fun parseChallenge(message: ByteArray): Challenge {
        require(message.size >= CHALLENGE_MIN && message.copyOfRange(0, SIGNATURE.size).contentEquals(SIGNATURE)) { "not an NTLM challenge" }
        val b = ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getInt(SIGNATURE.size) == 2) { "not an NTLM challenge" }
        val flags = b.getInt(FLAGS_AT)
        val challenge = message.copyOfRange(CHALLENGE_AT, CHALLENGE_AT + CHALLENGE_BYTES)
        val info = if (message.size >= TARGET_INFO_AT + SECBUF) {
            val len = b.getShort(TARGET_INFO_AT).toInt() and 0xFFFF
            val offset = b.getInt(TARGET_INFO_AT + 4)
            if (offset >= 0 && offset + len <= message.size) message.copyOfRange(offset, offset + len) else ByteArray(0)
        } else {
            ByteArray(0)
        }
        return Challenge(challenge, flags, info)
    }

    /** The answer to [challenge]. [clientChallenge] and [time] are for tests; normally random and now. */
    fun authenticate(
        challenge: Challenge,
        user: String,
        domain: String,
        password: String,
        clientChallenge: ByteArray = ByteArray(CHALLENGE_BYTES).also { SecureRandom().nextBytes(it) },
        time: ByteArray = challenge.timestamp ?: fileTime(System.currentTimeMillis()),
    ): ByteArray {
        val key = ntowfv2(password, user, domain)
        val temp = blob(time, clientChallenge, challenge.targetInfo)
        val proof = hmac(key, challenge.serverChallenge + temp)
        val nt = proof + temp
        // With the server's clock in the challenge, the LM answer is left as zeros (MS-NLMP 3.1.5.1.2).
        val lm = if (challenge.timestamp != null) ByteArray(LM_LENGTH) else hmac(key, challenge.serverChallenge + clientChallenge) + clientChallenge
        val domainBytes = domain.toByteArray(Charsets.UTF_16LE)
        val userBytes = user.toByteArray(Charsets.UTF_16LE)
        val workstation = ByteArray(0)
        val payload = listOf(lm, nt, domainBytes, userBytes, workstation, ByteArray(0))
        val out = ByteBuffer.allocate(HEADER_LENGTH + payload.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        out.put(SIGNATURE)
        out.putInt(3)
        var offset = HEADER_LENGTH
        for (field in payload) {
            out.putShort(field.size.toShort())
            out.putShort(field.size.toShort())
            out.putInt(offset)
            offset += field.size
        }
        out.putInt(challenge.flags and NEGOTIATE_FLAGS or (NEGOTIATE_FLAGS and UNICODE))
        payload.forEach { out.put(it) }
        return out.array()
    }

    /** NTOWFv2: HMAC-MD5 keyed by the MD4 of the password, over the upper-cased user name and the domain. */
    fun ntowfv2(password: String, user: String, domain: String): ByteArray =
        hmac(md4(password.toByteArray(Charsets.UTF_16LE)), (user.uppercase() + domain).toByteArray(Charsets.UTF_16LE))

    internal fun blob(time: ByteArray, clientChallenge: ByteArray, targetInfo: ByteArray): ByteArray =
        byteArrayOf(1, 1, 0, 0, 0, 0, 0, 0) + time + clientChallenge + ByteArray(4) + targetInfo + ByteArray(4)

    internal fun fileTime(millis: Long): ByteArray =
        ByteBuffer.allocate(CHALLENGE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(millis * TICKS_PER_MILLI + FILETIME_EPOCH_OFFSET).array()

    private fun md4(data: ByteArray): ByteArray = MD4Digest().run {
        update(data, 0, data.size)
        ByteArray(digestSize).also { doFinal(it, 0) }
    }

    internal fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacMD5").apply { init(SecretKeySpec(key, "HmacMD5")) }.doFinal(data)

    private const val HEADER_PART = 32
    private const val FLAGS_AT = 20
    private const val CHALLENGE_AT = 24
    private const val TARGET_INFO_AT = 40
    private const val SECBUF = 8
    private const val UNICODE = 0x1
    private const val LM_LENGTH = 24
}
