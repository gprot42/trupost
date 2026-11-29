package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import java.io.File
import java.util.Properties

/**
 * Local IMAP/SMTP server for manual testing on the emulator (which reaches this machine at 10.0.2.2).
 * Run: ./gradlew :providers:imap:runDevMailServer
 * Account: dev@local.test / password from DEV_PASSWORD below. Ports: IMAP 3143, SMTP 3025, POP3 3110,
 * ManageSieve 4190 (out-of-office and server rules), no TLS.
 * Prints each folder's contents whenever they change, so app actions can be checked server-side.
 */
object DevMailServer {
    const val USER = "dev@local.test"
    const val DEV_PASSWORD = "dev-only-password"

    @JvmStatic
    fun main(args: Array<String>) {
        val greenMail = GreenMail(
            arrayOf(ServerSetup(3143, "0.0.0.0", "imap"), ServerSetup(3025, "0.0.0.0", "smtp"), ServerSetup(3110, "0.0.0.0", "pop3")),
        )
        greenMail.start()
        greenMail.setUser(USER, USER, DEV_PASSWORD)
        greenMail.setUser("friend@local.test", "friend@local.test", DEV_PASSWORD)
        greenMail.setUser("unsub@local.test", "unsub@local.test", DEV_PASSWORD)
        val config = ImapConfig("127.0.0.1", 3143, Security.NONE, "127.0.0.1", 3025, Security.NONE, USER)
        ImapClient(config, DEV_PASSWORD).use { c -> listOf("Sent", "Trash", "Archive", "Drafts").forEach(c::ensureFolder) }

        val session = Session.getInstance(Properties())
        fun deliver(m: OutgoingMessage) = greenMail.userManager.getUser(USER).deliver(MimeMessage(session, MimeBuilder.build(m).inputStream()))
        val me = listOf(EmailAddress(USER, "Dev"))
        val first = OutgoingMessage(EmailAddress("rosa@club.test", "Rosa Lindqvist"), me, subject = "Climbing on Saturday?", body = "Are you in for Saturday at 10? Bring the long rope.\n\nRosa")
        // Fixed Message-ID so the reply below threads with it.
        greenMail.userManager.getUser(USER).deliver(
            MimeMessage(session, MimeBuilder.build(first).inputStream()).apply { setHeader("Message-ID", "<first@club.test>") },
        )
        val notes = File.createTempFile("route-notes", ".txt").apply { writeText("Route 1: easy\nRoute 2: overhang"); deleteOnExit() }
        deliver(OutgoingMessage(EmailAddress("rosa@club.test", "Rosa Lindqvist"), me, subject = "Re: Climbing on Saturday?",
            body = "Attached the route notes.", inReplyTo = "<first@club.test>", references = listOf("<first@club.test>"),
            attachments = listOf(OutgoingAttachment("route-notes.txt", "text/plain", notes.path))))
        deliver(OutgoingMessage(EmailAddress("news@bakery.test", "Corner Bakery"), me, subject = "This week's bread",
            body = "Sourdough is back on Thursday. Pre-order by Wednesday."))
        // A photo and a PDF, to see attachment previews.
        deliver(OutgoingMessage(EmailAddress("rosa@club.test", "Rosa Lindqvist"), me, subject = "Photos from the crag",
            body = "Here's the wall, and the topo for next time.",
            attachments = listOf(
                OutgoingAttachment("wall.png", "image/png", samplePhoto().path),
                OutgoingAttachment("topo.pdf", "application/pdf", samplePdf().path),
            )))
        // A newsletter whose only unsubscribe method is email, so the app's request is visible in this log.
        greenMail.userManager.getUser(USER).deliver(
            MimeMessage(session, MimeBuilder.build(OutgoingMessage(EmailAddress("weekly@news.test", "Weekly Digest"), me, subject = "Your weekly digest", body = "Ten links you might like.")).inputStream())
                .apply { setHeader("List-Unsubscribe", "<mailto:unsub@local.test?subject=unsubscribe>") },
        )

        // http://localhost:8091 is also a small SimpleLogin (API key "dev-simplelogin-key") for masked addresses;
        // http://localhost:8091/dav/ is a small CardDAV address book (any user name and password) with two contacts;
        // http://localhost:8091/deliver?from=a@b&name=A&subject=S&body=B[&html=H][&inReplyTo=<id>][&autocrypt=V] injects a new message;
        // http://localhost:8091/last shows the newest message sent through this server, raw.
        val http = java.net.ServerSocket(8091, 50, java.net.InetAddress.getByName("127.0.0.1"))
        Thread {
            while (true) {
                http.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val requestLine = reader.readLine().orEmpty() // GET /deliver?... HTTP/1.1
                    if (requestLine.contains(" /dav/")) {
                        socket.getOutputStream().write(addressBook(requestLine, reader))
                        return@use
                    }
                    if (requestLine.contains(" /api/")) {
                        socket.getOutputStream().write(simpleLogin(requestLine, reader))
                        return@use
                    }
                    val q = requestLine.split(' ').getOrElse(1) { "" }.substringAfter('?', "").split('&').filter { '=' in it }
                        .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                    if (requestLine.contains(" /last")) {
                        // The newest message anyone sent through this server, raw: to check what the app really sends.
                        val raw = greenMail.receivedMessages.lastOrNull()
                            ?.let { java.io.ByteArrayOutputStream().also(it::writeTo).toByteArray() } ?: "nothing sent yet\n".toByteArray()
                        socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${raw.size}\r\nConnection: close\r\n\r\n".toByteArray() + raw)
                        return@use
                    }
                    val reply = q["inReplyTo"]
                    val m = OutgoingMessage(
                        EmailAddress(q["from"] ?: "someone@else.test", q["name"]), me,
                        subject = q["subject"] ?: "Hello", body = q["body"] ?: "Hi there", html = q["html"],
                        inReplyTo = reply, references = listOfNotNull(reply),
                        // &autocrypt=<header value>: the sender's key, as a mail app with Autocrypt would add it.
                        autocrypt = q["autocrypt"],
                    )
                    greenMail.userManager.getUser(USER).deliver(MimeMessage(session, MimeBuilder.build(m).inputStream()))
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\ndelivered\n".toByteArray())
                }
            }
        }.apply { isDaemon = true }.start()
        val sieve =
            FakeManageSieve(mapOf(USER to DEV_PASSWORD), port = 4190, bind = java.net.InetAddress.getByName("0.0.0.0"))
        println("Dev mail server running. IMAP :3143, SMTP :3025, ManageSieve :4190, user $USER. Inject mail: http://localhost:8091/deliver")

        var last = ""
        while (true) {
            val snapshot = runCatching {
                ImapClient(config, DEV_PASSWORD).use { c ->
                    listOf("INBOX", "Archive", "Trash", "Sent", "Drafts").joinToString("\n") { f ->
                        val items = c.headers(f, c.uidsSince(f, java.util.Date(0)))
                            .joinToString("; ") { "${if (it.seen) "read" else "UNREAD"}${if (it.flagged) "+star" else ""} '${it.subject}'" }
                        "  $f: [$items]"
                    }
                } + "\n  friend@local.test received: " + greenMail.receivedMessages.filter { m -> m.allRecipients.any { it.toString() == "friend@local.test" } }.map { it.subject } +
                    "\n  unsub@local.test received: " + greenMail.receivedMessages.filter { m -> m.allRecipients.any { it.toString() == "unsub@local.test" } }.map { it.subject } +
                    "\n  Sieve (active: ${sieve.active[USER] ?: "none"}):\n" + sieve.scripts[USER].orEmpty().entries.joinToString("\n") { (name, text) ->
                        "  --- $name ---\n" + text.lineSequence().filterNot { it.startsWith("# trupost-settings") }.joinToString("\n") { "    $it" }
                    }
            }.getOrElse { "  (snapshot failed: ${it.message})" }
            if (snapshot != last) {
                println("[${java.time.LocalTime.now().withNano(0)}] server state:\n$snapshot")
                last = snapshot
            }
            Thread.sleep(2000)
        }
    }

    /** id → (address, enabled, note): a pretend SimpleLogin account. */
    private val aliases = java.util.concurrent.ConcurrentHashMap<Int, Triple<String, Boolean, String?>>(
        mapOf(1 to Triple("shop.x7@sl.local.test", true, "Corner shop")),
    )

    /** Answers SimpleLogin API calls (list, random new, toggle, delete) the way the real service does. */
    @Suppress("CyclomaticComplexMethod") // one branch per call it imitates
    private fun simpleLogin(requestLine: String, reader: java.io.BufferedReader): ByteArray {
        val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
        val length = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
        val body = CharArray(length).also { reader.read(it, 0, length) }.concatToString()
        fun reply(code: Int, json: String): ByteArray {
            val bytes = json.toByteArray()
            return "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes
        }
        if (headers.none { it.equals("Authentication: dev-simplelogin-key", ignoreCase = true) }) return reply(401, """{"error":"Wrong api key"}""")
        fun alias(id: Int) = aliases.getValue(id).let { (email, on, note) ->
            """{"id":$id,"email":"$email","enabled":$on,"note":${note?.let { "\"$it\"" } ?: "null"},"creation_timestamp":1764300000,"nb_forward":3}"""
        }
        val (method, target) = requestLine.split(' ').let { it[0] to it[1] }
        val path = target.substringBefore('?')
        return when {
            path == "/api/v2/aliases" -> {
                val page = if (target.contains("page_id=0")) aliases.keys.sorted().joinToString(",", transform = ::alias) else ""
                reply(200, """{"aliases":[$page]}""")
            }
            path == "/api/alias/random/new" -> {
                val id = (aliases.keys.maxOrNull() ?: 0) + 1
                val note = Regex("\"note\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
                aliases[id] = Triple("random.${id}x@sl.local.test", true, note)
                reply(201, alias(id))
            }
            path.endsWith("/toggle") -> {
                val id = path.removePrefix("/api/aliases/").removeSuffix("/toggle").toInt()
                aliases.computeIfPresent(id) { _, (e, on, n) -> Triple(e, !on, n) }
                reply(200, """{"enabled":${aliases[id]?.second}}""")
            }
            method == "DELETE" -> {
                aliases.remove(path.removePrefix("/api/aliases/").toInt())
                reply(200, """{"deleted":true}""")
            }
            else -> reply(404, """{"error":"not found"}""")
        }
    }

    /** Answers CardDAV requests for one address book at /dav/ with two cards, as a real server would. */
    private fun addressBook(requestLine: String, reader: java.io.BufferedReader): ByteArray {
        val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
        val length = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
        repeat(length) { reader.read() }
        if (headers.none { it.startsWith("Authorization:", ignoreCase = true) }) {
            return "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"dev\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
        }
        val cards = mapOf(
            "rosa" to "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Rosa Lindqvist\r\nEMAIL:rosa@club.test\r\nEND:VCARD\r\n",
            "kai" to "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Kai Nakamura\r\nEMAIL;TYPE=work:kai.nakamura@studio.test\r\nEND:VCARD\r\n",
        )
        fun response(href: String, props: String) =
            "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        val body = when {
            requestLine.startsWith("REPORT") ->
                cards.map { (n, v) -> response("/dav/$n.vcf", "<d:getetag>\"$n-1\"</d:getetag><c:address-data>$v</c:address-data>") }.joinToString("")
            else -> response("/dav/", "<d:resourcetype><d:collection/><c:addressbook/></d:resourcetype><d:displayname>Climbing club</d:displayname>") +
                cards.keys.joinToString("") { n -> response("/dav/$n.vcf", "<d:getetag>\"$n-1\"</d:getetag><d:resourcetype/>") }
        }
        val xml = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav">$body</d:multistatus>""".toByteArray()
        return "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml\r\nContent-Length: ${xml.size}\r\nConnection: close\r\n\r\n".toByteArray() + xml
    }

    /** A made-up picture (sky, a grey wall, a red climber), written as a PNG by hand: no desktop imaging here. */
    private fun samplePhoto(): File {
        val (w, h) = 1600 to 1200
        val rows = java.io.ByteArrayOutputStream()
        for (y in 0 until h) {
            rows.write(0) // no filter
            for (x in 0 until w) {
                val wall = y > h - (x * 0.6 + 200) && y > 150 + kotlin.math.abs(x - 900) * 0.9
                val climber = (x - 910) * (x - 910) + (y - 550) * (y - 550) < 900
                val sky = 120 + y * 100 / h
                val rgb = when {
                    climber -> intArrayOf(210, 40, 40)
                    wall -> intArrayOf(110, 110, 120)
                    else -> intArrayOf(sky, sky + 55, 240)
                }
                rgb.forEach { rows.write(it.coerceAtMost(255)) }
            }
        }
        fun chunk(out: java.io.DataOutputStream, type: String, data: ByteArray) {
            out.writeInt(data.size)
            val body = type.toByteArray() + data
            out.write(body)
            out.writeInt(java.util.zip.CRC32().apply { update(body) }.value.toInt())
        }
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { out ->
            out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            val header = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array()
            chunk(out, "IHDR", header)
            val packed = java.io.ByteArrayOutputStream()
            java.util.zip.DeflaterOutputStream(packed).use { it.write(rows.toByteArray()) }
            chunk(out, "IDAT", packed.toByteArray())
            chunk(out, "IEND", ByteArray(0))
        }
        return File.createTempFile("wall", ".png").apply { writeBytes(bytes.toByteArray()); deleteOnExit() }
    }

    /** A one-page PDF with a title and a line, written by hand so no PDF library is needed. */
    private fun samplePdf(): File {
        val content = "BT /F1 36 Tf 72 740 Td (Topo: North Wall) Tj ET 4 w 72 700 m 523 700 l S " +
            "BT /F1 18 Tf 72 660 Td (1. Easy slab   2. Overhang   3. Crack) Tj ET"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        )
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, o -> out.length.also { out.append("${i + 1} 0 obj\n$o\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", it)) }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return File.createTempFile("topo", ".pdf").apply { writeText(out.toString(), Charsets.ISO_8859_1); deleteOnExit() }
    }
}
