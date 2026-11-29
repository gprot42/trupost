package io.github.gprot42.trupost.providers.ews

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Against the worked example in MS-NLMP section 4.2.4 (NTLMv2). */
class NtlmTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private val serverChallenge = hex("0123456789abcdef")
    private val clientChallenge = hex("aaaaaaaaaaaaaaaa")
    private val time = ByteArray(8)

    /** AvPairs: NbDomainName "Domain", NbComputerName "Server", end. */
    private val targetInfo = hex("02000c00") + "Domain".toByteArray(Charsets.UTF_16LE) +
        hex("01000c00") + "Server".toByteArray(Charsets.UTF_16LE) + hex("00000000")

    @Test
    fun `NTOWFv2 matches the specification`() {
        assertEquals("0c868a403bfd7a93a3001ef22ef02e3f", Ntlm.ntowfv2("Password", "User", "Domain").hex())
    }

    @Test
    fun `the LMv2 and NTLMv2 proofs match the specification`() {
        val key = Ntlm.ntowfv2("Password", "User", "Domain")
        assertEquals("86c35097ac9cec102554764a57cccc19", Ntlm.hmac(key, serverChallenge + clientChallenge).hex())
        val proof = Ntlm.hmac(key, serverChallenge + Ntlm.blob(time, clientChallenge, targetInfo))
        assertEquals("68cd0ab851e51c96aabc927bebef6a1c", proof.hex())
    }

    @Test
    fun `a challenge is read and answered in the right layout`() {
        val challenge = challengeMessage()
        val parsed = Ntlm.parseChallenge(challenge)
        assertArrayEquals(serverChallenge, parsed.serverChallenge)
        assertArrayEquals(targetInfo, parsed.targetInfo)

        val answer = Ntlm.authenticate(parsed, "User", "Domain", "Password", clientChallenge, time)
        val b = ByteBuffer.wrap(answer).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3, b.getInt(8))
        fun field(at: Int) = answer.copyOfRange(b.getInt(at + 4), b.getInt(at + 4) + b.getShort(at).toInt())
        assertEquals("86c35097ac9cec102554764a57cccc19aaaaaaaaaaaaaaaa", field(12).hex())
        assertEquals("68cd0ab851e51c96aabc927bebef6a1c", field(20).copyOfRange(0, 16).hex())
        assertEquals("Domain", String(field(28), Charsets.UTF_16LE))
        assertEquals("User", String(field(36), Charsets.UTF_16LE))
    }

    @Test
    fun `the first message says NTLM`() {
        val m = Ntlm.negotiate()
        assertEquals("NTLMSSP", String(m, 0, 7, Charsets.US_ASCII))
        assertEquals(1, ByteBuffer.wrap(m).order(ByteOrder.LITTLE_ENDIAN).getInt(8))
    }

    private fun challengeMessage(): ByteArray {
        val b = ByteBuffer.allocate(48 + targetInfo.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("NTLMSSP\u0000".toByteArray(Charsets.US_ASCII)).putInt(2)
        b.putShort(0).putShort(0).putInt(48) // target name: empty
        b.putInt(0xE2898215.toInt())
        b.put(serverChallenge).putLong(0)
        b.putShort(targetInfo.size.toShort()).putShort(targetInfo.size.toShort()).putInt(48)
        b.put(targetInfo)
        return b.array()
    }
}
