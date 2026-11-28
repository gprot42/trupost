package io.github.gprot42.trupost.core.mime

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID

/**
 * The MIME wrapping S/MIME needs around a signature. Done by hand, on bytes, because a signature covers the exact
 * bytes of the signed part: a mail library that re-wraps a line or reorders a header would break it.
 */
object SmimeMime {
    class Signed(val content: ByteArray, val signature: ByteArray)

    /**
     * Line endings as S/MIME requires them (CR LF) before anything is signed: verifiers convert to this form
     * before checking, so signing any other form would never verify.
     */
    fun canonical(entity: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(entity.size + entity.size / 40)
        var previous = 0
        for (b in entity) {
            val c = b.toInt()
            if (c == '\n'.code && previous != '\r'.code) out.write('\r'.code)
            out.write(c)
            previous = c
        }
        return out.toByteArray()
    }

    /** A `multipart/signed` entity: [content] (already canonical, exactly as it was signed), then the signature. */
    fun signedEntity(content: ByteArray, signatureDer: ByteArray): ByteArray {
        val boundary = "signed-" + UUID.randomUUID().toString().replace("-", "")
        val out = ByteArrayOutputStream(content.size + signatureDer.size * 2)
        fun line(text: String = "") = out.write((text + "\r\n").toByteArray(Charsets.US_ASCII))
        line("Content-Type: multipart/signed; protocol=\"application/pkcs7-signature\"; micalg=sha-256; boundary=\"$boundary\"")
        line()
        line("--$boundary")
        out.write(content)
        line()
        line("--$boundary")
        line("Content-Type: application/pkcs7-signature; name=\"smime.p7s\"")
        line("Content-Transfer-Encoding: base64")
        line("Content-Disposition: attachment; filename=\"smime.p7s\"")
        line()
        out.write(Base64.getMimeEncoder(LINE, "\r\n".toByteArray()).encode(signatureDer))
        line()
        line("--$boundary--")
        return out.toByteArray()
    }

    /**
     * Splits a `multipart/signed` entity into the exact bytes that were signed and the signature. Null if the
     * entity isn't one, or is put together in a way we can't take apart safely.
     */
    fun splitSigned(entity: ByteArray): Signed? {
        val text = String(entity, Charsets.ISO_8859_1) // one char per byte, so positions are byte positions
        val headerEnd = HEADER_END.find(text)
        val boundary = headerEnd?.let { signedBoundary(text.substring(0, it.range.first)) }
        if (headerEnd == null || boundary == null) return null

        val marks = Regex("(?m)^--" + Regex.escape(boundary) + "(--)?[ \t]*\r?$").findAll(text, headerEnd.range.last + 1).toList()
        if (marks.size < PARTS + 1) return null
        // The line break before a boundary belongs to the boundary, not to the part.
        fun part(from: MatchResult, to: MatchResult): String =
            text.substring(lineEnd(text, from.range.last), to.range.first).removeSuffix("\n").removeSuffix("\r")
        val content = part(marks[0], marks[1])
        val signaturePart = part(marks[1], marks[2])
        val signature = HEADER_END.find(signaturePart)?.range?.last?.plus(1)
            ?.let { start -> runCatching { Base64.getMimeDecoder().decode(signaturePart.substring(start).trim()) }.getOrNull() }
        return signature?.let { Signed(content.toByteArray(Charsets.ISO_8859_1), it) }
    }

    /** The boundary of a `multipart/signed` entity, read from its headers; null for any other kind of entity. */
    private fun signedBoundary(rawHeaders: String): String? {
        val headers = rawHeaders.replace(Regex("\r?\n[ \t]+"), " ")
        val contentType = Regex("(?im)^content-type:(.*)$").find(headers)?.groupValues?.get(1).orEmpty()
        if (!contentType.contains("multipart/signed", ignoreCase = true)) return null
        return Regex("(?i)boundary=\"?([^\";\\s]+)\"?").find(contentType)?.groupValues?.get(1)
    }

    /** The headers of an entity as one lower-case string with folded lines joined, for a quick look at its type. */
    fun headersOf(entity: ByteArray): String {
        val text = String(entity, 0, minOf(entity.size, PEEK), Charsets.ISO_8859_1)
        val end = HEADER_END.find(text)?.range?.first ?: text.length
        return text.substring(0, end).replace(Regex("\r?\n[ \t]+"), " ").lowercase()
    }

    /** The decoded body of a single-part entity sent in base64 (how a "smime.p7m" travels). */
    fun base64Body(entity: ByteArray): ByteArray? {
        val text = String(entity, Charsets.ISO_8859_1)
        val start = HEADER_END.find(text)?.range?.last?.plus(1) ?: return null
        return runCatching { Base64.getMimeDecoder().decode(text.substring(start).trim()) }.getOrNull()
    }

    private fun lineEnd(text: String, index: Int): Int {
        val newline = text.indexOf('\n', index)
        return if (newline < 0) text.length else newline + 1
    }

    private val HEADER_END = Regex("\r?\n\r?\n")
    private const val LINE = 64
    private const val PARTS = 2
    private const val PEEK = 8_192
}
