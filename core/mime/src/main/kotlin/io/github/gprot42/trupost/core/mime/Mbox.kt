package io.github.gprot42.trupost.core.mime

import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Writes messages one after another into an mbox file, the format Thunderbird, Apple Mail, mutt and most other
 * mail programs import. The "mboxrd" variant: each message starts with a "From " line, and any line in a message
 * that already starts with "From " (after any number of ">") gets one more ">", so readers can undo it exactly.
 */
class Mbox(private val out: OutputStream) {
    private val fromDate = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.ENGLISH).withZone(ZoneOffset.UTC)

    /** Adds one message: [raw] is the message as RFC 822 bytes. */
    fun add(raw: ByteArray, sender: String, receivedAt: Instant) {
        val address = sender.trim().replace(Regex("""\s+"""), "").ifEmpty { "MAILER-DAEMON" }
        out.write("From $address ${fromDate.format(receivedAt)}\n".toByteArray(Charsets.US_ASCII))
        // Line by line in bytes: a message can mix encodings, and must come out exactly as it went in.
        var start = 0
        val text = normalised(raw)
        while (start < text.size) {
            val end = text.indexOf('\n'.code.toByte(), start).let { if (it < 0) text.size else it + 1 }
            if (quotesFrom(text, start)) out.write('>'.code)
            out.write(text, start, end - start)
            start = end
        }
        if (text.isEmpty() || text.last() != '\n'.code.toByte()) out.write('\n'.code)
        out.write('\n'.code)
    }

    /** CRLF line ends become LF, as mbox files use. */
    private fun normalised(raw: ByteArray): ByteArray {
        val result = java.io.ByteArrayOutputStream(raw.size)
        for (i in raw.indices) {
            if (raw[i] == '\r'.code.toByte() && i + 1 < raw.size && raw[i + 1] == '\n'.code.toByte()) continue
            result.write(raw[i].toInt())
        }
        return result.toByteArray()
    }

    /** True when the line starting at [at] is ">*From ". */
    private fun quotesFrom(text: ByteArray, at: Int): Boolean {
        var i = at
        while (i < text.size && text[i] == '>'.code.toByte()) i++
        val from = "From ".toByteArray(Charsets.US_ASCII)
        return i + from.size <= text.size && from.indices.all { text[i + it] == from[it] }
    }

    private fun ByteArray.indexOf(b: Byte, from: Int): Int {
        for (i in from until size) if (this[i] == b) return i
        return -1
    }
}
