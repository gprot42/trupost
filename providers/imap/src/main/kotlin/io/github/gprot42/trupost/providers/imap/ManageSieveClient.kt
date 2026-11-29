package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.common.NetworkRoute
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** The server answered NO (or BYE) to a ManageSieve command. [code] is its response code, such as QUOTA. */
open class SieveException(message: String, val code: String? = null) : IOException(message)

/** The user name or password was refused. */
class SieveAuthException(message: String) : SieveException(message)

/**
 * A minimal ManageSieve client (RFC 5804): the protocol mail servers such as Dovecot, Cyrus and Stalwart offer
 * for uploading Sieve filters, which the server then runs on every message as it arrives, phone or no phone.
 *
 * One instance is one connection; always [close] it. The password only travels after STARTTLS, unless the
 * account itself is set up without encryption (a server on your own network). Goes through the app's proxy when
 * one is set, like every other connection.
 */
class ManageSieveClient(
    private val host: String,
    private val port: Int,
    private val requireTls: Boolean,
    private val timeoutMs: Int = TIMEOUT_MS,
) : Closeable {
    private var socket: Socket? = null
    private lateinit var input: InputStream
    private lateinit var output: OutputStream

    /** What the server said it can do, by capability name: SIEVE, SASL, STARTTLS, IMPLEMENTATION… */
    var capabilities: Map<String, String> = emptyMap()
        private set

    /** The Sieve extensions the server runs: fileinto, vacation, imap4flags, date, include… */
    val extensions: Set<String> get() = capabilities["SIEVE"].orEmpty().split(' ').filter { it.isNotBlank() }.map { it.lowercase() }.toSet()

    @Suppress("ThrowsCount") // each step of signing in can be refused
    fun connect(username: String, password: String) {
        val plain = open()
        socket = plain
        attach(plain)
        capabilities = readCapabilities()
        if (requireTls) {
            if ("STARTTLS" !in capabilities) throw SieveException("server offers no encryption for filters")
            command("STARTTLS")
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
            tls.soTimeout = timeoutMs
            tls.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
                tls.close()
                throw SieveException("the filter server's certificate is not for $host")
            }
            socket = tls
            attach(tls)
            capabilities = readCapabilities()
        }
        val mechanisms = capabilities["SASL"].orEmpty().uppercase().split(' ')
        if ("PLAIN" !in mechanisms) throw SieveException("server doesn't accept a password sign-in for filters")
        val token = Base64.getEncoder().encodeToString("\u0000$username\u0000$password".toByteArray(Charsets.UTF_8))
        val done = send("AUTHENTICATE \"PLAIN\" ${quote(token)}")
        if (!done.ok) throw SieveAuthException(done.text ?: "sign-in refused")
    }

    /** Every script on the server, and which one is active (at most one is). */
    fun listScripts(): List<Pair<String, Boolean>> {
        val lines = mutableListOf<List<Token>>()
        val done = send("LISTSCRIPTS", lines)
        if (!done.ok) throw SieveException(done.text ?: "LISTSCRIPTS refused", done.code)
        return lines.mapNotNull { line ->
            val name = (line.firstOrNull() as? Token.Text)?.value ?: return@mapNotNull null
            name to line.drop(1).any { it is Token.Atom && it.value.equals("ACTIVE", ignoreCase = true) }
        }
    }

    /** The script's text, or null if there is no script by that name. */
    fun getScript(name: String): String? {
        val lines = mutableListOf<List<Token>>()
        val done = send("GETSCRIPT ${quote(name)}", lines)
        if (!done.ok) return if (done.code.equals("NONEXISTENT", ignoreCase = true)) null else throw SieveException(done.text ?: "GETSCRIPT refused", done.code)
        return lines.firstOrNull()?.filterIsInstance<Token.Text>()?.firstOrNull()?.value
    }

    /** Uploads (or replaces) a script. The server checks it first and refuses one it can't run, saying why. */
    fun putScript(name: String, script: String) {
        val done = send("PUTSCRIPT ${quote(name)} ${literal(script)}")
        if (!done.ok) throw SieveException(done.text ?: "the server refused the filters", done.code)
    }

    /** Makes [name] the script the server runs; an empty name turns filtering off. */
    fun setActive(name: String) {
        val done = send("SETACTIVE ${quote(name)}")
        if (!done.ok) throw SieveException(done.text ?: "SETACTIVE refused", done.code)
    }

    fun deleteScript(name: String) {
        val done = send("DELETESCRIPT ${quote(name)}")
        if (!done.ok && !done.code.equals("NONEXISTENT", ignoreCase = true)) throw SieveException(done.text ?: "DELETESCRIPT refused", done.code)
    }

    override fun close() {
        val s = socket ?: return
        runCatching { if (!s.isClosed) send("LOGOUT") }
        runCatching { s.close() }
        socket = null
    }

    // ---- the wire ----

    private fun open(): Socket {
        val via = NetworkRoute.current.value
        val s = Socket()
        s.soTimeout = timeoutMs
        if (via == null) {
            s.connect(InetSocketAddress(host, port), timeoutMs)
        } else {
            // An HTTP CONNECT tunnel, as the mail library does for IMAP: the proxy looks up the server's name.
            s.connect(InetSocketAddress(via.host, via.port), timeoutMs)
            val out = s.getOutputStream()
            out.write("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            val head = readProxyHead(s.getInputStream())
            if (!head.startsWith("HTTP/1.") || head.split(' ').getOrNull(1) != "200") {
                s.close()
                throw IOException("proxy refused the connection: ${head.lineSequence().firstOrNull()}")
            }
        }
        return s
    }

    private fun readProxyHead(stream: InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (!bytes.toString(Charsets.ISO_8859_1.name()).endsWith("\r\n\r\n")) {
            val b = stream.read()
            if (b < 0 || bytes.size() > MAX_PROXY_HEAD) throw IOException("proxy closed the connection")
            bytes.write(b)
        }
        return bytes.toString(Charsets.ISO_8859_1.name())
    }

    private fun attach(s: Socket) {
        input = BufferedInputStream(s.getInputStream())
        output = s.getOutputStream()
    }

    private fun readCapabilities(): Map<String, String> {
        val lines = mutableListOf<List<Token>>()
        val done = readUntilDone(lines)
        if (!done.ok) throw SieveException(done.text ?: "server refused the connection")
        return lines.mapNotNull { line ->
            val name = (line.firstOrNull() as? Token.Text)?.value ?: return@mapNotNull null
            name.uppercase() to ((line.getOrNull(1) as? Token.Text)?.value ?: "")
        }.toMap()
    }

    private fun command(line: String) {
        val done = send(line)
        if (!done.ok) throw SieveException(done.text ?: "$line refused", done.code)
    }

    private fun send(line: String, lines: MutableList<List<Token>>? = null): Done {
        output.write((line + "\r\n").toByteArray(Charsets.UTF_8))
        output.flush()
        return readUntilDone(lines ?: mutableListOf())
    }

    private fun readUntilDone(lines: MutableList<List<Token>>): Done {
        while (true) {
            val tokens = readLine()
            val first = tokens.firstOrNull() as? Token.Atom
            when (first?.value?.uppercase()) {
                "OK", "NO", "BYE" -> {
                    val code = tokens.filterIsInstance<Token.Code>().firstOrNull()?.value?.substringBefore(' ')
                    val text = tokens.drop(1).filterIsInstance<Token.Text>().firstOrNull()?.value
                    return Done(first.value.equals("OK", ignoreCase = true), code, text)
                }
                else -> lines += tokens
            }
        }
    }

    /** One response line as tokens. A literal's bytes are part of the line they start on. */
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements") // a small hand-written tokenizer
    private fun readLine(): List<Token> {
        val tokens = mutableListOf<Token>()
        while (true) {
            val c = input.read()
            when {
                c < 0 -> throw IOException("filter server closed the connection")
                c == '\r'.code -> continue
                c == '\n'.code -> return tokens
                c == ' '.code -> continue
                c == '"'.code -> tokens += Token.Text(readQuoted())
                c == '{'.code -> tokens += Token.Text(readLiteral())
                c == '('.code -> tokens += Token.Code(readCode())
                else -> tokens += Token.Atom(readAtom(c))
            }
        }
    }

    private fun readQuoted(): String {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            when {
                c < 0 -> throw IOException("filter server closed the connection")
                c == '\\'.code -> bytes.write(input.read())
                c == '"'.code -> return bytes.toString(Charsets.UTF_8.name())
                else -> bytes.write(c)
            }
        }
    }

    @Suppress("ThrowsCount") // each way a server can send a broken literal
    private fun readLiteral(): String {
        val count = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw IOException("filter server closed the connection")
            if (c == '}'.code) break
            if (c != '+'.code) count.append(c.toChar())
        }
        val size = count.toString().toIntOrNull()?.takeIf { it in 0..MAX_SCRIPT_BYTES } ?: throw IOException("bad literal size from the filter server")
        if (input.read() != '\r'.code || input.read() != '\n'.code) throw IOException("bad literal from the filter server")
        val bytes = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(bytes, read, size - read)
            if (n < 0) throw IOException("filter server closed the connection")
            read += n
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun readCode(): String {
        val text = StringBuilder()
        var depth = 1
        while (depth > 0) {
            val c = input.read()
            if (c < 0) throw IOException("filter server closed the connection")
            if (c == '('.code) depth++
            if (c == ')'.code) depth--
            if (depth > 0) text.append(c.toChar())
        }
        return text.toString()
    }

    private fun readAtom(first: Int): String {
        val text = StringBuilder().append(first.toChar())
        input.mark(1)
        while (true) {
            val c = input.read()
            if (c < 0 || c.toChar() in ATOM_ENDS) {
                input.reset()
                return text.toString()
            }
            text.append(c.toChar())
            input.mark(1)
        }
    }

    private sealed interface Token {
        data class Atom(val value: String) : Token
        data class Text(val value: String) : Token
        data class Code(val value: String) : Token
    }

    private data class Done(val ok: Boolean, val code: String?, val text: String?)

    companion object {
        const val DEFAULT_PORT = 4190
        private const val TIMEOUT_MS = 20_000
        private const val MAX_PROXY_HEAD = 8 * 1024
        private const val MAX_SCRIPT_BYTES = 1024 * 1024
        private const val ATOM_ENDS = " \r\n"

        internal fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        /** A non-synchronising literal: the server takes the bytes without first saying "go ahead". */
        internal fun literal(s: String) = "{${s.toByteArray(Charsets.UTF_8).size}+}\r\n$s"
    }
}
