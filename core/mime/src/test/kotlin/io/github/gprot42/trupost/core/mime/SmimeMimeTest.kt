package io.github.gprot42.trupost.core.mime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmimeMimeTest {
    @Test
    fun `line endings become cr lf without doubling existing ones`() {
        assertEquals("a\r\nb\r\nc\r\n", String(SmimeMime.canonical("a\nb\r\nc\n".toByteArray())))
    }

    @Test
    fun `a signed entity splits back into exactly what was signed`() {
        val content = SmimeMime.canonical("Content-Type: text/plain\n\nHello,\nworld.\n\n".toByteArray())
        val signature = ByteArray(700) { (it * 7).toByte() }
        val entity = SmimeMime.signedEntity(content, signature)
        assertTrue(SmimeMime.headersOf(entity).contains("multipart/signed"))
        val split = checkNotNull(SmimeMime.splitSigned(entity))
        assertArrayEquals(content, split.content)
        assertArrayEquals(signature, split.signature)
    }

    @Test
    fun `a signed entity from another mail app splits too`() {
        val other = "Content-Type: multipart/signed; micalg=sha-256;\r\n protocol=\"application/pkcs7-signature\";\r\n boundary=XYZ\r\n\r\n" +
            "This is a signed message.\r\n--XYZ\r\nContent-Type: text/plain\r\n\r\nBody line\r\n--XYZ\r\n" +
            "Content-Type: application/pkcs7-signature; name=smime.p7s\r\nContent-Transfer-Encoding: base64\r\n\r\nAQID\r\n--XYZ--\r\n"
        val split = checkNotNull(SmimeMime.splitSigned(other.toByteArray()))
        assertEquals("Content-Type: text/plain\r\n\r\nBody line", String(split.content))
        assertArrayEquals(byteArrayOf(1, 2, 3), split.signature)
    }

    @Test
    fun `other entities are not mistaken for signed ones`() {
        assertNull(SmimeMime.splitSigned("Content-Type: text/plain\r\n\r\nhi".toByteArray()))
        assertNull(SmimeMime.splitSigned("garbage".toByteArray()))
        assertArrayEquals(byteArrayOf(1, 2, 3), SmimeMime.base64Body("Content-Type: application/pkcs7-mime\r\n\r\nAQID\r\n".toByteArray()))
    }
}
