package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import com.icegreen.greenmail.util.ServerSetupTest
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.Flags
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Date
import java.util.Properties

/** Runs the IMAP/SMTP client against GreenMail, a real in-process mail server. */
class ImapClientTest {
    private lateinit var greenMail: GreenMail
    private lateinit var config: ImapConfig
    private val me = "me@local.test"

    @Before
    fun setUp() {
        // Free ports picked at start: Gradle runs the debug and release unit tests at the same time.
        greenMail = GreenMail(ServerSetup.dynamicPort(ServerSetupTest.SMTP_IMAP)).apply { start() }
        greenMail.setUser(me, me, "secret")
        greenMail.setUser("bob@local.test", "bob@local.test", "bobpw")
        config = ImapConfig(
            imapHost = "127.0.0.1", imapPort = greenMail.imap.port, imapSecurity = Security.NONE,
            smtpHost = "127.0.0.1", smtpPort = greenMail.smtp.port, smtpSecurity = Security.NONE,
            username = me,
        )
        client().use { c -> c.ensureFolder("Sent"); c.ensureFolder("Trash") }
    }

    @After
    fun tearDown() = greenMail.stop()

    private fun client(password: String = "secret") = ImapClient(config, password)

    private fun deliver(message: OutgoingMessage) {
        val raw = MimeBuilder.build(message)
        greenMail.userManager.getUser(me).deliver(MimeMessage(Session.getInstance(Properties()), raw.inputStream()))
    }

    private fun msg(subject: String, body: String = "Hello", inReplyTo: String? = null, refs: List<String> = emptyList(), files: List<OutgoingAttachment> = emptyList()) =
        OutgoingMessage(
            from = EmailAddress("alice@local.test", "Alice Ö"), to = listOf(EmailAddress(me)), cc = listOf(EmailAddress("carol@local.test")),
            subject = subject, body = body, inReplyTo = inReplyTo, references = refs, attachments = files,
        )

    @Test
    fun `folders can be made, renamed and removed only when empty`() {
        client().use { c ->
            assertEquals("Receipts", c.createFolder("Receipts"))
            assertNull("a second one with the same name is refused", c.createFolder("Receipts"))
            assertTrue("Receipts" in c.folders())

            assertEquals("Bills", c.renameFolder("Receipts", "Bills"))
            assertTrue("Bills" in c.folders())
            assertFalse("Receipts" in c.folders())
            assertNull("can't rename onto an existing folder", c.renameFolder("Bills", "Trash"))

            c.append("Bills", MimeBuilder.build(msg("Invoice")), seen = true)
            assertFalse("a folder with mail stays", c.deleteEmptyFolder("Bills"))
            assertTrue("Bills" in c.folders())

            c.createFolder("Empty")
            assertTrue(c.deleteEmptyFolder("Empty"))
            assertFalse("Empty" in c.folders())
            assertTrue("already gone is fine", c.deleteEmptyFolder("Empty"))
        }
    }

    @Test
    fun `wrong password is an authentication failure`() {
        try {
            client("nope").use { it.connect() }
            throw AssertionError("expected failure")
        } catch (_: AuthenticationFailedException) {
        }
    }

    @Test
    fun `finds special folders by name when the server has no SPECIAL-USE`() = client().use { c ->
        val roles = c.roles()
        assertEquals("Sent", roles.sent)
        assertEquals("Trash", roles.trash)
        assertNull(roles.archive)
    }

    @Test
    fun `lists recent mail with headers needed for threading`() = client().use { c ->
        deliver(msg("Plans ☕", inReplyTo = "<root@x>", refs = listOf("<root@x>")))
        val uids = c.uidsSince("INBOX", Date(System.currentTimeMillis() - 86_400_000))
        val m = c.headers("INBOX", uids).single()
        assertEquals("Plans ☕", m.subject)
        assertEquals(EmailAddress("alice@local.test", "Alice Ö"), m.from)
        assertEquals("<root@x>", m.references)
        assertTrue(m.cc.contains("carol@local.test"))
        assertFalse(m.seen)
        assertNotNull(m.messageId)
        assertEquals("<root@x>", ImapEngine.threadRoot(m, "fallback"))
    }

    @Test
    fun `new mail since uidNext and flag changes are detected`() = client().use { c ->
        deliver(msg("one"))
        val before = c.status("INBOX")
        deliver(msg("two"))
        assertEquals(listOf("two"), c.headersFrom("INBOX", before.uidNext).map { it.subject })

        val uids = c.uidsSince("INBOX", Date(0))
        c.setFlag("INBOX", uids.take(1), Flags.Flag.SEEN, true)
        c.setFlag("INBOX", uids.take(1), Flags.Flag.FLAGGED, true)
        assertEquals(true to true, c.flags("INBOX", uids)[uids.first()])
    }

    @Test
    fun `parses body and downloads attachments by part path`() = client().use { c ->
        val file = File.createTempFile("notes", ".txt").apply { writeText("rope, harness"); deleteOnExit() }
        deliver(msg("gear", body = "See attached.", files = listOf(OutgoingAttachment("gear list.txt", "text/plain", file.path))))
        val uid = c.uidsSince("INBOX", Date(0)).single()
        val body = c.body("INBOX", uid)!!
        assertEquals("See attached.", body.plainText?.trim())
        val att = body.attachments.single()
        assertEquals("gear list.txt", att.filename)
        assertEquals("rope, harness", String(c.downloadPart("INBOX", uid, att.partPath)))
    }

    @Test
    fun `move removes from source and can be found by Message-ID`() = client().use { c ->
        deliver(msg("to archive"))
        val uid = c.uidsSince("INBOX", Date(0)).single()
        val messageId = c.headers("INBOX", listOf(uid)).single().messageId!!
        c.ensureFolder("Archive")
        c.move("INBOX", listOf(uid), "Archive")

        assertTrue(c.flags("INBOX", listOf(uid)).isEmpty()) // gone from INBOX → sync treats as removed
        val found = c.findByMessageId("Archive", messageId)
        assertNotNull(found)
        assertEquals("to archive", c.headers("Archive", listOf(found!!)).single().subject)
    }

    @Test
    fun `server search matches subject and body`() = client().use { c ->
        deliver(msg("Lisbon trip", body = "flight details"))
        deliver(msg("Unrelated", body = "the climbing wall"))
        assertEquals(1, c.search("INBOX", "climbing", 10).size)
        assertEquals(1, c.search("INBOX", "Lisbon", 10).size)
    }

    @Test
    fun `sends over SMTP and files a copy in Sent`() = client().use { c ->
        val raw = MimeBuilder.build(
            OutgoingMessage(
                from = EmailAddress(me), to = listOf(EmailAddress("bob@local.test")), bcc = listOf(EmailAddress("secret@local.test")),
                subject = "Hi Bob", body = "Rope is packed.",
            ),
        )
        c.verifySmtp()
        c.send(raw)
        assertTrue(greenMail.waitForIncomingEmail(5_000, 2)) // bob + bcc recipient
        val received = greenMail.receivedMessages.first { it.allRecipients.any { r -> r.toString() == "bob@local.test" } }
        assertEquals("Hi Bob", received.subject)
        assertNull("Bcc must not be visible to recipients", received.getHeader("Bcc"))

        c.append("Sent", raw, seen = true)
        val sent = c.headers("Sent", c.uidsSince("Sent", Date(0))).single()
        assertEquals("Hi Bob", sent.subject)
        assertTrue(sent.seen)
    }

    @Test
    fun `a draft is saved, read back whole, replaced and removed`() = client().use { c ->
        val folder = c.ensureFolder("Drafts")
        fun draft(subject: String) = MimeBuilder.build(
            OutgoingMessage(from = EmailAddress(me), to = listOf(EmailAddress("bob@local.test")), subject = subject, body = "Not done yet"),
        )
        val first = c.append(folder, draft("Plan"), seen = true, draft = true)!!
        assertEquals(listOf(first), c.liveUids(folder))
        assertEquals("Plan", io.github.gprot42.trupost.core.mime.DraftMime.parse(c.raw(folder, first)!!).subject)

        val second = c.append(folder, draft("Plan v2"), seen = true, draft = true)!!
        c.delete(folder, listOf(first))
        assertEquals(listOf(second), c.liveUids(folder))
        assertNull(c.raw(folder, first))
        assertEquals("bob@local.test", io.github.gprot42.trupost.core.mime.DraftMime.parse(c.raw(folder, second)!!).to)
    }

    @Test
    fun `reading a body does not mark the message read`() = client().use { c ->
        deliver(msg("peek", body = "unopened"))
        val uid = c.uidsSince("INBOX", Date(0)).single()
        c.body("INBOX", uid)
        assertFalse(c.flags("INBOX", listOf(uid))[uid]!!.first)
    }

    @Test
    fun `IDLE wakes up when mail arrives and times out when none does`() {
        client().use { c ->
            assertTrue(c.supportsIdle)
            val started = System.currentTimeMillis()
            assertFalse(c.waitForChange("INBOX", 1_000))
            assertTrue(System.currentTimeMillis() - started in 900..10_000)

            val delivery = Thread {
                Thread.sleep(500)
                deliver(msg("Pushed"))
            }.apply { start() }
            assertTrue(c.waitForChange("INBOX", 15_000))
            delivery.join()
        }
    }

    @Test
    fun `closing from another thread ends an IDLE wait`() {
        val c = client()
        assertTrue(c.supportsIdle)
        val closer = Thread {
            Thread.sleep(500)
            c.close()
        }.apply { start() }
        val started = System.currentTimeMillis()
        runCatching { c.waitForChange("INBOX", 30_000) }
        assertTrue("IDLE should end soon after close", System.currentTimeMillis() - started < 10_000)
        closer.join()
    }

    @Test
    fun `status reports MODSEQ only when the server has CONDSTORE`() {
        client().use { c ->
            val status = c.status("INBOX")
            if (c.supportsCondstore) assertNotNull(status.highestModSeq) else assertNull(status.highestModSeq)
        }
    }
}
