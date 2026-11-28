package io.github.gprot42.trupost.core.crypto.card

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * A way to exchange commands with a smartcard: NFC, USB, or a test double. [transceive] takes one command APDU
 * and returns the response with its two status bytes at the end.
 */
interface CardTransport : AutoCloseable {
    @Throws(IOException::class)
    fun transceive(command: ByteArray): ByteArray

    override fun close() = Unit
}

/** The card said no. [status] is the ISO 7816 status word, e.g. 0x6982. */
open class CardException(message: String, val status: Int = 0) : IOException(message)

/** The PIN was wrong; [triesLeft] more tries before the card blocks it. */
class WrongPinException(val triesLeft: Int) : CardException("wrong PIN, $triesLeft tries left", StatusWrongPin)

/** Too many wrong PINs: only the admin PIN or reset code can unblock it, on a computer. */
class PinBlockedException : CardException("PIN blocked", StatusBlocked)

private const val StatusWrongPin = 0x63C0
private const val StatusBlocked = 0x6983

/** The three key slots of an OpenPGP card. */
enum class CardSlot(val fingerprintIndex: Int, val attributesTag: Int, val controlReference: Int) {
    SIGN(0, 0xC1, 0xB6),
    DECRYPT(1, 0xC2, 0xB8),
    AUTHENTICATE(2, 0xC3, 0xA4),
}

/** What a card says about itself, read without the PIN. */
data class CardInfo(
    /** Manufacturer and serial number, as GnuPG shows them: "0006 12345678". */
    val serial: String,
    /** The v4 fingerprint of the key in each slot, upper-case hex; absent for an empty slot. */
    val fingerprints: Map<CardSlot, String>,
    /** OpenPGP algorithm ID of each slot's key: 1 RSA, 18 ECDH, 19 ECDSA, 22 EdDSA. */
    val algorithms: Map<CardSlot, Int>,
    /** Tries left for the user PIN before it blocks. */
    val pinTriesLeft: Int,
    /**
     * The public key in each slot, as the card gives it: an RSA modulus, or a curve point (raw for Curve25519 and
     * Curve448, uncompressed for NIST and Brainpool). Matches keys whose fingerprint the card can't hold, such as
     * version 6 keys (32-byte fingerprints; cards store 20).
     */
    val publicKeys: Map<CardSlot, ByteArray> = emptyMap(),
)

/**
 * Talks to the OpenPGP application on a smartcard or security key (YubiKey, Nitrokey, Token2, Gnuk…), following
 * the OpenPGP Card specification 3.4. Only what a mail app needs: read the card, check the PIN, decrypt and sign.
 * The secret keys never leave the card; this class only ever sees results.
 *
 * Long commands are sent with command chaining and long answers fetched with GET RESPONSE, both of which every
 * OpenPGP card supports, so no reader has to support extended-length APDUs.
 */
class OpenPgpCard(private val transport: CardTransport) {

    /** Selects the OpenPGP application; must come first. */
    fun select() {
        command(INS_SELECT, P1_SELECT_BY_NAME, 0, AID)
    }

    fun info(): CardInfo {
        val data = command(INS_GET_DATA, 0x00, TAG_APPLICATION_DATA, ByteArray(0), expectData = true)
        val aid = Tlv.find(data, 0x4F) ?: throw CardException("card has no application ID")
        val fingerprints = Tlv.find(data, 0xC5)
        val pinStatus = Tlv.find(data, 0xC4)
        return CardInfo(
            serial = serialOf(aid),
            fingerprints = CardSlot.entries.mapNotNull { slot ->
                val start = slot.fingerprintIndex * FINGERPRINT_BYTES
                val fp = fingerprints?.takeIf { it.size >= start + FINGERPRINT_BYTES }?.copyOfRange(start, start + FINGERPRINT_BYTES)
                fp?.takeIf { bytes -> bytes.any { it != 0.toByte() } }?.let { slot to hex(it) }
            }.toMap(),
            algorithms = CardSlot.entries.mapNotNull { slot ->
                Tlv.find(data, slot.attributesTag)?.firstOrNull()?.let { slot to (it.toInt() and 0xFF) }
            }.toMap(),
            pinTriesLeft = pinStatus?.getOrNull(PIN_TRIES_OFFSET)?.toInt()?.and(0xFF) ?: UNKNOWN_TRIES,
            publicKeys = listOf(CardSlot.SIGN, CardSlot.DECRYPT).mapNotNull { slot -> publicKey(slot)?.let { slot to it } }.toMap(),
        )
    }

    /**
     * The public key in [slot] (GENERATE ASYMMETRIC KEY PAIR in its read-only mode, which changes nothing), or null
     * for an empty slot or a card that won't say.
     */
    fun publicKey(slot: CardSlot): ByteArray? {
        val template = byteArrayOf(slot.controlReference.toByte(), 0)
        // Reading the public key needs no PIN, so any refusal means an empty slot or a card that won't say.
        val answer = runCatching { command(INS_GENERATE, P1_READ_PUBLIC_KEY, 0, template, expectData = true) }
            .getOrElse { if (it is CardException) return null else throw it }
        return Tlv.find(answer, TAG_MODULUS) ?: Tlv.find(answer, TAG_POINT)
    }

    /** Checks the user PIN for [slot]'s use: signing (one signature) or decrypting. */
    fun verifyPin(pin: CharArray, slot: CardSlot) {
        val bytes = String(pin).toByteArray(Charsets.UTF_8)
        try {
            command(INS_VERIFY, 0x00, if (slot == CardSlot.SIGN) PW1_SIGN else PW1_OTHER, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** PSO: DECIPHER. [data] is already in the card's format (see [CardDecryption]). */
    fun decipher(data: ByteArray): ByteArray = command(INS_PSO, 0x80, 0x86, data, expectData = true)

    /** PSO: COMPUTE DIGITAL SIGNATURE over [data] (a DigestInfo for RSA, the bare hash for elliptic curves). */
    fun sign(data: ByteArray): ByteArray = command(INS_PSO, 0x9E, 0x9A, data, expectData = true)

    /**
     * Sends one command, chained in pieces when the data is long, and gathers the whole answer. Throws
     * [CardException] (or one of its kinds) on any status but success.
     */
    private fun command(ins: Int, p1: Int, p2: Int, data: ByteArray, expectData: Boolean = false): ByteArray {
        val chunks = if (data.isEmpty()) listOf(data) else data.toList().chunked(MAX_SHORT_DATA) { it.toByteArray() }
        var response = ByteArray(0)
        chunks.forEachIndexed { i, chunk ->
            val last = i == chunks.lastIndex
            response = transport.transceive(apdu(if (last) CLA else CLA_CHAINING, ins, p1, p2, chunk, expectData && last))
            if (!last) check(status(response), allowMore = false)
        }
        val out = ByteArrayOutputStream()
        while (true) {
            val sw = status(response)
            out.write(response, 0, response.size - 2)
            if (sw and 0xFF00 != SW_MORE_DATA) {
                check(sw, allowMore = false)
                return out.toByteArray()
            }
            response = transport.transceive(byteArrayOf(CLA.toByte(), INS_GET_RESPONSE.toByte(), 0, 0, (sw and 0xFF).toByte()))
        }
    }

    @Suppress("ThrowsCount") // each status means something different to the person holding the key
    private fun check(sw: Int, allowMore: Boolean) {
        when {
            sw == SW_OK -> Unit
            allowMore && sw and 0xFF00 == SW_MORE_DATA -> Unit
            sw and 0xFFF0 == StatusWrongPin -> WrongPinException(sw and 0x0F).let { throw if (it.triesLeft == 0) PinBlockedException() else it }
            sw == StatusBlocked -> throw PinBlockedException()
            else -> throw CardException(describe(sw), sw)
        }
    }

    private fun describe(sw: Int): String = when (sw) {
        0x6982 -> "the PIN hasn't been checked"
        0x6985 -> "conditions of use not satisfied"
        0x6A82 -> "no OpenPGP application on this card"
        0x6A88 -> "no key in that slot"
        0x6D00, 0x6E00 -> "command not supported"
        else -> "card error %04X".format(sw)
    }

    private companion object {
        const val CLA = 0x00
        const val CLA_CHAINING = 0x10
        const val INS_SELECT = 0xA4
        const val INS_GET_DATA = 0xCA
        const val INS_VERIFY = 0x20
        const val INS_PSO = 0x2A
        const val INS_GET_RESPONSE = 0xC0
        const val INS_GENERATE = 0x47
        const val P1_READ_PUBLIC_KEY = 0x81
        const val TAG_MODULUS = 0x81
        const val TAG_POINT = 0x86
        const val P1_SELECT_BY_NAME = 0x04
        const val TAG_APPLICATION_DATA = 0x6E
        const val PW1_SIGN = 0x81
        const val PW1_OTHER = 0x82
        const val SW_OK = 0x9000
        const val SW_MORE_DATA = 0x6100
        const val MAX_SHORT_DATA = 255
        const val FINGERPRINT_BYTES = 20
        const val PIN_TRIES_OFFSET = 4
        const val UNKNOWN_TRIES = -1

        /** The OpenPGP application's registered ID; selecting by this prefix finds any version. */
        val AID = byteArrayOf(0xD2.toByte(), 0x76, 0x00, 0x01, 0x24, 0x01)

        fun apdu(cla: Int, ins: Int, p1: Int, p2: Int, data: ByteArray, expectData: Boolean): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(cla.toByte(), ins.toByte(), p1.toByte(), p2.toByte()))
            if (data.isNotEmpty()) {
                out.write(data.size)
                out.write(data)
            }
            // Le = 0: "up to 256 bytes"; anything longer arrives through GET RESPONSE.
            if (expectData) out.write(0)
            return out.toByteArray()
        }

        fun status(response: ByteArray): Int {
            if (response.size < 2) throw CardException("short answer from the card")
            return (response[response.size - 2].toInt() and 0xFF shl 8) or (response.last().toInt() and 0xFF)
        }

        /** AID bytes: D2 76 00 01 24 01 | version (2) | manufacturer (2) | serial (4) | RFU (2). */
        fun serialOf(aid: ByteArray): String =
            if (aid.size >= 14) "${hex(aid.copyOfRange(8, 10))} ${hex(aid.copyOfRange(10, 14))}" else hex(aid)

        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it) }
    }
}

/** Just enough BER-TLV to find a data object inside the card's nested answers. */
internal object Tlv {
    /** The value of the first object with [tag], searched through constructed objects too. */
    fun find(data: ByteArray, tag: Int): ByteArray? {
        var i = 0
        while (i < data.size) {
            val header = header(data, i) ?: return null
            val value = data.copyOfRange(header.valueStart, header.valueStart + header.length)
            val found = if (header.tag == tag) value else if (header.constructed) find(value, tag) else null
            if (found != null) return found
            i = header.valueStart + header.length
        }
        return null
    }

    private class Header(val tag: Int, val constructed: Boolean, val valueStart: Int, val length: Int)

    /** The tag and length at [start]; null if they run past the end. */
    private fun header(data: ByteArray, start: Int): Header? {
        var i = start
        fun next(): Int? = data.getOrNull(i++)?.toInt()?.and(0xFF)
        val first = next() ?: return null
        var tag = first
        // Multi-byte tag: the following bytes continue while their high bit is set.
        if (first and 0x1F == 0x1F) {
            do {
                val b = next() ?: return null
                tag = (tag shl 8) or b
            } while (b and 0x80 != 0)
        }
        var length = next() ?: return null
        if (length and 0x80 != 0) {
            val count = length and 0x7F
            length = 0
            repeat(count) { length = (length shl 8) or (next() ?: 0) }
        }
        return Header(tag, first and 0x20 != 0, i, length).takeIf { length >= 0 && i + length <= data.size }
    }

    /** One object, with its tag (1 or 2 bytes) and length encoded. */
    fun encode(tag: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        if (tag > 0xFF) out.write(tag shr 8)
        out.write(tag and 0xFF)
        when {
            value.size < 0x80 -> out.write(value.size)
            value.size <= 0xFF -> { out.write(0x81); out.write(value.size) }
            else -> { out.write(0x82); out.write(value.size shr 8); out.write(value.size and 0xFF) }
        }
        out.write(value)
        return out.toByteArray()
    }
}
