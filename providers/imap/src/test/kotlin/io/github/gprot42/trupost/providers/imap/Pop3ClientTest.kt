package io.github.gprot42.trupost.providers.imap

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import com.icegreen.greenmail.util.ServerSetupTest
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingAttachment
import io.github.gprot42.trupost.core.model.OutgoingMessage
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Properties

/** The POP3 client against GreenMail's POP3 server. */
class Pop3ClientTest {
    private lateinit var greenMail: GreenMail
    private lateinit var config: ImapConfig
    private val me = "me@local.test"

    @Before
    fun setUp() {
        greenMail = GreenMail(ServerSetup.dynamicPort(ServerSetupTest.SMTP_POP3)).apply { start() }
        greenMail.setUser(me, me, "secret")
        config = ImapConfig(
            imapHost = "127.0.0.1", imapPort = greenMail.pop3.port, imapSecurity = Security.NONE,
            smtpHost = "127.0.0.1", smtpPort = greenMail.smtp.port, smtpSecurity = Security.NONE,
            username = me, incoming = Incoming.POP3,
        )
    }

    @After
    fun tearDown() = greenMail.stop()

    private fun deliver(subject: String, file: OutgoingAttachment? = null) {
        val message = OutgoingMessage(
            from = EmailAddress("alice@local.test", "Alice"), to = listOf(EmailAddress(me)), subject = subject,
            body = "Hello from $subject", attachments = listOfNotNull(file),
        )
        greenMail.userManager.getUser(me).deliver(MimeMessage(Session.getInstance(Properties()), MimeBuilder.build(message).inputStream()))
    }

    @Test
    fun `lists messages by unique ID, reads headers, body, an attachment and the original, and deletes nothing`() {
        deliver("first")
        val bytes = "report contents".toByteArray()
        val file = File.createTempFile("report", ".txt").apply { writeBytes(bytes); deleteOnExit() }
        deliver("second", OutgoingAttachment("report.txt", "text/plain", file.path))
        Pop3Client(config, "secret").use { c ->
            val uids = c.uids()
            assertEquals(2, uids.size)
            assertEquals(uids, c.uids()) // the same IDs every time
            val headers = c.headers(uids.toSet())
            assertEquals(setOf("first", "second"), headers.values.map { it.subject }.toSet())
            assertEquals("alice@local.test", headers.getValue(uids[0]).from?.address)

            val second = uids.single { headers.getValue(it).subject == "second" }
            val body = c.body(second)!!
            assertTrue(body.plainText.orEmpty().contains("Hello from second"))
            val attachment = body.attachments.single()
            assertEquals("report.txt", attachment.filename)
            assertArrayEquals(bytes, c.part(second, attachment.partPath))
            assertTrue(String(c.raw(second)!!).contains("Subject: second"))
            assertNull(c.body("no-such-id"))
        }
        // Reading left the mailbox as it was.
        Pop3Client(config, "secret").use { assertEquals(2, it.uids().size) }
        assertEquals(2, greenMail.receivedMessages.size)
    }

    @Test
    fun `a wrong password is an authentication failure`() {
        assertThrows(AuthenticationFailedException::class.java) { Pop3Client(config, "wrong").use { it.connect() } }
    }

    @Test
    fun `deletes only the messages asked for, and fetches several whole`() {
        deliver("keep")
        deliver("remove")
        Pop3Client(config, "secret").use { c ->
            val bySubject = c.headers(c.uids().toSet()).entries.associate { (uid, m) -> m.subject to uid }
            val whole = c.raws(bySubject.values.toSet())
            assertEquals(2, whole.size)
            assertTrue(String(whole.getValue(bySubject.getValue("remove"))).contains("Hello from remove"))
            assertEquals(1, c.delete(setOf(bySubject.getValue("remove"))))
        }
        Pop3Client(config, "secret").use { c ->
            val left = c.headers(c.uids().toSet()).values.map { it.subject }
            assertEquals(listOf("keep"), left)
            assertEquals(0, c.delete(emptySet()))
        }
    }
}
