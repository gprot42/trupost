package io.github.gprot42.trupost.core.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AutocryptTest {
    private val key = ByteArray(300) { it.toByte() }
    private val keydata = Base64.getEncoder().encodeToString(key)

    @Test
    fun `our own header is folded and reads back`() {
        val value = Autocrypt.headerValue("me@example.org", keydata)
        assertTrue(value.lines().all { it.length <= 78 })
        val parsed = checkNotNull(Autocrypt.parse(value))
        assertEquals("me@example.org", parsed.address)
        assertArrayEquals(key, parsed.keydata)
        assertTrue(parsed.preferEncrypt)
    }

    @Test
    fun `headers we must not trust are dropped whole`() {
        assertNull(Autocrypt.parse("addr=a@example.org; newthing=1; keydata=$keydata"))
        assertNull(Autocrypt.parse("addr=a@example.org"))
        assertNull(Autocrypt.parse("keydata=$keydata"))
        assertNull(Autocrypt.parse("addr=a@example.org; keydata=***not base64***"))
        // Attributes starting with an underscore are ones the standard lets us skip.
        assertEquals("a@example.org", Autocrypt.parse("addr=A@Example.org; _future=x; keydata=$keydata")?.address)
    }

    @Test
    fun `a key is believed only from mail that really came from that address`() {
        val header = checkNotNull(Autocrypt.parse("addr=alice@example.org; keydata=$keydata"))
        val pass = "mx.example.net; dkim=pass header.d=example.org; spf=pass; dmarc=pass"
        val fail = "mx.example.net; dkim=fail; spf=fail; dmarc=fail"
        // Names another address than the sender: never.
        assertFalse(Autocrypt.mayAccept(header, "mallory@example.org", pass, haveKeyAlready = false))
        // Passed the provider's checks: yes, even to replace a key.
        assertTrue(Autocrypt.mayAccept(header, "Alice@example.org", pass, haveKeyAlready = true))
        // Failed them: never, even with no key yet.
        assertFalse(Autocrypt.mayAccept(header, "alice@example.org", fail, haveKeyAlready = false))
        // The provider said nothing: only a first key, never a replacement.
        assertTrue(Autocrypt.mayAccept(header, "alice@example.org", null, haveKeyAlready = false))
        assertFalse(Autocrypt.mayAccept(header, "alice@example.org", null, haveKeyAlready = true))
    }
}
