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
 * Account: dev@local.test / password from DEV_PASSWORD below. Ports: IMAP 3143, SMTP 3025, no TLS.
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
        // A newsletter whose only unsubscribe method is email, so the app's request is visible in this log.
        greenMail.userManager.getUser(USER).deliver(
            MimeMessage(session, MimeBuilder.build(OutgoingMessage(EmailAddress("weekly@news.test", "Weekly Digest"), me, subject = "Your weekly digest", body = "Ten links you might like.")).inputStream())
                .apply { setHeader("List-Unsubscribe", "<mailto:unsub@local.test?subject=unsubscribe>") },
        )

        // http://localhost:8091/deliver?from=a@b&name=A&subject=S&body=B[&html=H][&inReplyTo=<id>][&autocrypt=V] injects a new message;
        // http://localhost:8091/last shows the newest message sent through this server, raw.
        val http = java.net.ServerSocket(8091, 50, java.net.InetAddress.getByName("127.0.0.1"))
        Thread {
            while (true) {
                http.accept().use { socket ->
                    val requestLine = socket.getInputStream().bufferedReader().readLine().orEmpty() // GET /deliver?... HTTP/1.1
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
        println("Dev mail server running. IMAP :3143, SMTP :3025, user $USER. Inject mail: http://localhost:8091/deliver")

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
                    "\n  unsub@local.test received: " + greenMail.receivedMessages.filter { m -> m.allRecipients.any { it.toString() == "unsub@local.test" } }.map { it.subject }
            }.getOrElse { "  (snapshot failed: ${it.message})" }
            if (snapshot != last) {
                println("[${java.time.LocalTime.now().withNano(0)}] server state:\n$snapshot")
                last = snapshot
            }
            Thread.sleep(2000)
        }
    }
}
