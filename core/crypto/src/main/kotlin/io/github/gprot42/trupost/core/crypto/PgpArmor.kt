package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.bcpg.ArmoredOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** ASCII armor: finding blocks inside mail text, and writing our own. */
internal object PgpArmor {
    const val MESSAGE = "PGP MESSAGE"
    const val PUBLIC_KEY = "PGP PUBLIC KEY BLOCK"
    const val PRIVATE_KEY = "PGP PRIVATE KEY BLOCK"

    /** Every complete block with this label, in order. Plain searching: a regex would backtrack on big mails. */
    fun blocks(text: String, label: String): List<String> {
        val begin = "-----BEGIN $label-----"
        val end = "-----END $label-----"
        val found = ArrayList<String>()
        var from = text.indexOf(begin)
        while (from >= 0) {
            val stop = text.indexOf(end, from + begin.length)
            if (stop < 0) break
            found += text.substring(from, stop + end.length)
            from = text.indexOf(begin, stop + end.length)
        }
        return found
    }

    /** No "Version:" header: it would tell every correspondent which library and release we run. */
    fun write(body: (OutputStream) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        ArmoredOutputStream.builder().clearHeaders().build(bytes).use(body)
        return bytes.toByteArray()
    }

    /** Key IDs the way GnuPG prints them: sixteen upper-case hex digits. */
    fun keyIdHex(keyId: Long): String = "%016X".format(keyId)
}
