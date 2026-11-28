package io.github.gprot42.trupost.providers.carddav

import org.junit.Assert.assertEquals
import org.junit.Test

class VCardTest {
    @Test
    fun readsNamesAndAddresses() {
        val cards = VCard.parse(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Ana Pérez\\, PhD\r\nEMAIL;TYPE=INTERNET:Ana@Example.org\r\nitem1.EMAIL;type=pref:ana@work.example\r\n" +
                "TEL:+1 555\r\nEND:VCARD\r\n" +
                "BEGIN:VCARD\r\nVERSION:4.0\r\nN:Smith;John;;Dr.;\r\nEMAIL:mailto:john@example.org\r\nEND:VCARD\r\n",
        )
        assertEquals(CardContact("Ana Pérez, PhD", listOf("ana@example.org", "ana@work.example")), cards[0])
        assertEquals(CardContact("Dr. John Smith", listOf("john@example.org")), cards[1])
    }

    @Test
    fun foldedLinesAreJoined() {
        val card = VCard.parse("BEGIN:VCARD\nFN:A very long na\n me\nEMAIL:long@exa\n mple.org\nEND:VCARD\n").single()
        assertEquals(CardContact("A very long name", listOf("long@example.org")), card)
    }

    @Test
    fun cardsWithoutAddressesAndJunkAreSkipped() {
        val cards = VCard.parse("BEGIN:VCARD\nFN:Phone only\nTEL:123\nEND:VCARD\nBEGIN:VCARD\nFN:Bad\nEMAIL:not an address\nEND:VCARD\nrandom text")
        assertEquals(emptyList<CardContact>(), cards)
    }
}
