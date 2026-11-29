package io.github.gprot42.trupost.providers.imap

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * A small ManageSieve server (RFC 5804) for tests and the dev mail server: keeps each user's scripts in memory and
 * checks that a script only requires extensions it says it has. No STARTTLS: it stands in for a server on your own
 * network, as accounts set up without encryption use.
 */
class FakeManageSieve(
    private val users: Map<String, String>,
    port: Int = 0,
    bind: InetAddress = InetAddress.getLoopbackAddress(),
    val extensions: List<String> = listOf("fileinto", "vacation", "imap4flags", "date", "relational", "include"),
) : AutoCloseable {
    private val server = ServerSocket(port, BACKLOG, bind)
    val port: Int get() = server.localPort

    /** Scripts by user, then by name. */
    val scripts = ConcurrentHashMap<String, MutableMap<String, String>>()
    val active = ConcurrentHashMap<String, String>()

    init {
        thread(isDaemon = true, name = "fake-managesieve") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { serve(socket) }; runCatching { socket.close() } }
            }
        }
    }

    override fun close() = server.close()

    @Suppress("CyclomaticComplexMethod", "LongMethod") // one branch per command
    private fun serve(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        greet(out)
        var user: String? = null
        while (true) {
            val (line, literal) = readCommand(input) ?: return
            val words = arguments(line)
            val command = line.substringBefore(' ').uppercase()
            if (user == null && command !in OPEN_COMMANDS) {
                write(out, "NO \"sign in first\""); continue
            }
            val mine = user?.let { scripts.getOrPut(it) { linkedMapOf() } }
            when (command) {
                "CAPABILITY" -> greet(out)
                "AUTHENTICATE" -> {
                    val parts = String(Base64.getDecoder().decode(words.getOrElse(1) { "" }), Charsets.UTF_8).split('\u0000')
                    if (parts.size == 3 && users[parts[1]] == parts[2]) {
                        user = parts[1]; write(out, "OK \"signed in\"")
                    } else {
                        write(out, "NO \"wrong password\"")
                    }
                }
                "LISTSCRIPTS" -> {
                    mine!!.keys.forEach { name -> write(out, quote(name) + if (active[user] == name) " ACTIVE" else "") }
                    write(out, "OK")
                }
                "GETSCRIPT" -> {
                    val text = mine!![words[0]]
                    if (text == null) {
                        write(out, "NO (NONEXISTENT) \"no such script\"")
                    } else {
                        out.write("{${text.toByteArray(Charsets.UTF_8).size}}\r\n".toByteArray()); out.write(text.toByteArray(Charsets.UTF_8))
                        write(out, ""); write(out, "OK")
                    }
                }
                "PUTSCRIPT" -> {
                    val text = literal.orEmpty()
                    val required = Regex("""require\s*\[([^\]]*)]""").find(text)?.groupValues?.get(1).orEmpty()
                        .split(',').map { it.trim().trim('"') }.filter { it.isNotEmpty() }
                    val unknown = required - extensions.toSet()
                    if (unknown.isNotEmpty()) {
                        write(out, "NO \"unsupported: ${unknown.joinToString()}\"")
                    } else {
                        mine!![words[0]] = text; write(out, "OK")
                    }
                }
                "SETACTIVE" -> {
                    val name = words[0]
                    when {
                        name.isEmpty() -> { active.remove(user); write(out, "OK") }
                        name in mine!! -> { active[user!!] = name; write(out, "OK") }
                        else -> write(out, "NO (NONEXISTENT) \"no such script\"")
                    }
                }
                "DELETESCRIPT" -> {
                    val name = words[0]
                    when {
                        active[user] == name -> write(out, "NO (ACTIVE) \"script is active\"")
                        mine!!.remove(name) == null -> write(out, "NO (NONEXISTENT) \"no such script\"")
                        else -> write(out, "OK")
                    }
                }
                "LOGOUT" -> { write(out, "OK \"bye\""); return }
                else -> write(out, "NO \"unknown command\"")
            }
        }
    }

    private fun greet(out: OutputStream) {
        write(out, "\"IMPLEMENTATION\" \"Trupost test server\"")
        write(out, "\"SASL\" \"PLAIN\"")
        write(out, "\"SIEVE\" \"${extensions.joinToString(" ")}\"")
        write(out, "\"VERSION\" \"1.0\"")
        write(out, "OK \"ready\"")
    }

    /** A command line, and the literal it carries ({n+} at the end of the line), if any. */
    private fun readCommand(input: InputStream): Pair<String, String?>? {
        val line = readLine(input) ?: return null
        val match = Regex("""\{(\d+)\+?}$""").find(line) ?: return line to null
        val size = match.groupValues[1].toInt()
        val bytes = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(bytes, read, size - read)
            if (n < 0) return null
            read += n
        }
        readLine(input)
        return line.removeRange(match.range).trimEnd() to String(bytes, Charsets.UTF_8)
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return bytes.toString(Charsets.UTF_8.name()).removeSuffix("\r")
            bytes.write(c)
        }
    }

    /** The quoted strings on a command line, unescaped. */
    private fun arguments(line: String): List<String> =
        Regex(""""((?:[^"\\]|\\.)*)"""").findAll(line).map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }.toList()

    private fun write(out: OutputStream, line: String) {
        out.write((line + "\r\n").toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private companion object {
        const val BACKLOG = 8
        val OPEN_COMMANDS = setOf("AUTHENTICATE", "LOGOUT", "CAPABILITY")
    }
}
