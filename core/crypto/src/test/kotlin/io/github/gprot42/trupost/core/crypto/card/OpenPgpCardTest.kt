package io.github.gprot42.trupost.core.crypto.card

import io.github.gprot42.trupost.core.crypto.Pgp
import io.github.gprot42.trupost.core.crypto.PgpSignature
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card conversation and the OpenPGP around it, against [SoftCard] holding real keys of each common kind. */
class OpenPgpCardTest {
    private val text = "Signed and sealed on a security key.\nÄö€\n".toByteArray()

    private fun connect(card: SoftCard): Pair<OpenPgpCard, CardInfo> {
        val client = OpenPgpCard(card)
        client.select()
        return client to client.info()
    }

    @Test
    fun readsWhatTheCardHolds() {
        val made = SoftCard.curve25519()
        val (_, info) = connect(made.card())
        assertEquals("0006 12345678", info.serial)
        assertEquals(setOf(CardSlot.SIGN, CardSlot.DECRYPT), info.fingerprints.keys)
        assertEquals(22, info.algorithms[CardSlot.SIGN])
        assertEquals(18, info.algorithms[CardSlot.DECRYPT])
        assertEquals(3, info.pinTriesLeft)
        val certificate = Pgp.certificateForCard(info, made.publicArmored.toByteArray())
        assertNotNull(certificate)
        assertTrue(Pgp.cardCanDecrypt(info, certificate!!.armored))
        assertTrue(Pgp.cardCanSign(info, certificate.armored))
    }

    @Test
    fun curve25519() = roundTrip(SoftCard.curve25519())

    /** RSA-2048 ciphertext is 257 bytes with its padding byte: sent in two chained commands. */
    @Test
    fun rsa() = roundTrip(SoftCard.rsa())

    @Test
    fun nistP256() = roundTrip(SoftCard.p256())

    /** Ed448 and X448: RFC 9580's Curve448 algorithms. */
    @Test
    fun curve448() = roundTrip(SoftCard.curve448())

    /** A version 6 key: no fingerprint on the card, found by its public key instead. */
    @Test
    fun version6() = roundTrip(SoftCard.v6())

    @Test
    fun aVersion6KeyIsFoundByItsPublicKey() {
        val made = SoftCard.v6()
        val (_, info) = connect(made.card())
        assertTrue(info.fingerprints.isEmpty())
        assertEquals(setOf(CardSlot.SIGN, CardSlot.DECRYPT), info.publicKeys.keys)
        assertNotNull(Pgp.certificateForCard(info, made.publicArmored.toByteArray()))
        assertEquals(null, Pgp.certificateForCard(info, SoftCard.v6().publicArmored.toByteArray()))
    }

    @Test
    fun nistP256WhenTheCardAnswersWithAPoint() = roundTrip(SoftCard.p256(), answerWithPoint = true)

    /** Mail to the card's key opens with the card; mail signed by the card verifies against its certificate. */
    private fun roundTrip(made: SoftCard.Companion.Made, answerWithPoint: Boolean = false) {
        val (card, info) = connect(made.card(chunk = 40, answerWithPoint = answerWithPoint))
        val key = Pgp.cardKey(made.publicArmored, info, card)

        val toCard = Pgp.encrypt(text, listOf(made.publicArmored))
        card.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.DECRYPT)
        assertArrayEquals(text, Pgp.decryptWithCard(toCard, key).plain)

        card.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.SIGN)
        val signed = Pgp.encryptSignedByCard(text, listOf(made.publicArmored), key)
        val opened = Pgp.decryptWithCard(signed, key, verifyWithArmored = listOf(made.publicArmored))
        assertArrayEquals(text, opened.plain)
        assertTrue("signature: ${opened.signature}", opened.signature is PgpSignature.Good)
    }

    @Test
    fun theSigningPinIsGoodForOneSignatureOnly() {
        val made = SoftCard.curve25519()
        val (card, info) = connect(made.card())
        val key = Pgp.cardKey(made.publicArmored, info, card)
        card.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.SIGN)
        Pgp.encryptSignedByCard(text, listOf(made.publicArmored), key)
        val again = assertThrows(CardException::class.java) {
            Pgp.encryptSignedByCard(text, listOf(made.publicArmored), key)
        }
        assertEquals(0x6982, again.status)
    }

    @Test
    fun nothingOpensWithoutThePin() {
        val made = SoftCard.curve25519()
        val (card, info) = connect(made.card())
        val message = Pgp.encrypt(text, listOf(made.publicArmored))
        val refused = assertThrows(CardException::class.java) {
            Pgp.decryptWithCard(message, Pgp.cardKey(made.publicArmored, info, card))
        }
        assertEquals(0x6982, refused.status)
    }

    @Test
    fun wrongPinsCountDownThenBlock() {
        val (card, _) = connect(SoftCard.curve25519().card())
        assertEquals(2, assertThrows(WrongPinException::class.java) { card.verifyPin("000000".toCharArray(), CardSlot.DECRYPT) }.triesLeft)
        assertEquals(1, assertThrows(WrongPinException::class.java) { card.verifyPin("000000".toCharArray(), CardSlot.DECRYPT) }.triesLeft)
        assertThrows(PinBlockedException::class.java) { card.verifyPin("000000".toCharArray(), CardSlot.DECRYPT) }
        assertThrows(PinBlockedException::class.java) { card.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.DECRYPT) }
    }

    @Test
    fun aCertificateForAnotherKeyIsNotTaken() {
        val (_, info) = connect(SoftCard.curve25519().card())
        val other = SoftCard.curve25519()
        assertEquals(null, Pgp.certificateForCard(info, other.publicArmored.toByteArray()))
    }

    @Test
    fun messagesForOtherKeysAreNotSentToTheCard() {
        val made = SoftCard.curve25519()
        val soft = made.card()
        val (card, info) = connect(soft)
        card.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.DECRYPT)
        val forSomeoneElse = Pgp.encrypt(text, listOf(SoftCard.curve25519().publicArmored))
        val before = soft.commands
        assertThrows(io.github.gprot42.trupost.core.crypto.PgpException.NoMatchingKey::class.java) {
            Pgp.decryptWithCard(forSomeoneElse, Pgp.cardKey(made.publicArmored, info, card))
        }
        assertEquals(before, soft.commands)
    }

    @Test
    fun tlvFindsNestedObjects() {
        val data = Tlv.encode(0x6E, Tlv.encode(0x5F52, byteArrayOf(1, 2)) + Tlv.encode(0x73, Tlv.encode(0xC5, ByteArray(200) { 7 })))
        assertArrayEquals(byteArrayOf(1, 2), Tlv.find(data, 0x5F52))
        assertEquals(200, Tlv.find(data, 0xC5)!!.size)
        assertEquals(null, Tlv.find(data, 0xC6))
    }
}
