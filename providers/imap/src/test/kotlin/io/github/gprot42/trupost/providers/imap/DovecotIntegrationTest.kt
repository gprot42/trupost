package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import io.github.gprot42.trupost.core.mime.MimeBuilder
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingMessage
import jakarta.mail.Flags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.Date
import java.util.UUID

/**
 * Runs the IMAP client against a real server with CONDSTORE, QRESYNC and IDLE (GreenMail has none of the first
 * two). Skipped unless IMAP_IT_HOST is set. With a throwaway Dovecot (see docs/dev-mail-server.md):
 *
 *   IMAP_IT_HOST=127.0.0.1 IMAP_IT_PORT=1143 IMAP_IT_PASSWORD=dev-only-password \
 *     ./gradlew :providers:imap:testDebugUnitTest --tests '*DovecotIntegrationTest'
 *
 * Each test uses a fresh mailbox, so the server needs to accept any username with the test password.
 */
class DovecotIntegrationTest {
    private val host = System.getenv("IMAP_IT_HOST")
    private lateinit var config: ImapConfig
    private lateinit var password: String

    @Before
    fun setUp() {
        val host = host
        assumeTrue("set IMAP_IT_HOST to run against a real IMAP server", host != null)
        checkNotNull(host)
        password = System.getenv("IMAP_IT_PASSWORD") ?: "dev-only-password"
        config = ImapConfig(
            imapHost = host, imapPort = System.getenv("IMAP_IT_PORT")?.toInt() ?: 143, imapSecurity = Security.NONE,
            smtpHost = host, smtpPort = 25, smtpSecurity = Security.NONE,
            username = "it-${UUID.randomUUID().toString().take(8)}@local.test",
        )
    }

    private fun client(qresync: Boolean = true) = ImapClient(config, password, allowQresync = qresync)

    private fun append(c: ImapClient, subject: String) {
        val message = OutgoingMessage(
            from = EmailAddress("sam@x.test"),
            to = listOf(EmailAddress(config.username)),
            subject = subject,
            body = "Hi",
        )
        c.append("INBOX", MimeBuilder.build(message), seen = false)
    }

    private fun allUids(c: ImapClient) = c.uidsSince("INBOX", Date(0)).sorted()

    @Test
    fun `server advertises what the app uses`() = client().use { c ->
        assertTrue(c.supportsCondstore)
        assertTrue(c.supportsQresync)
        assertTrue(c.supportsIdle)
        assertNotNull(c.status("INBOX").highestModSeq)
    }

    @Test
    fun `an untouched folder is skipped, a changed one asks only for changes`() = client().use { c ->
        repeat(3) { append(c, "Message $it") }
        val first = c.status("INBOX")
        val state = FolderStateEntity("a", "INBOX", first.uidValidity, first.uidNext, first.highestModSeq)
        assertEquals(FolderSyncPlan.Unchanged, FolderSyncPlan.decide(state, c.status("INBOX")))

        client().use { other -> other.setFlag("INBOX", listOf(allUids(other).first()), Flags.Flag.SEEN, true) }
        assertEquals(FolderSyncPlan.ChangedSince(first.highestModSeq!!), FolderSyncPlan.decide(state, c.status("INBOX")))
    }

    @Test
    fun `QRESYNC reports flag changes and deletions since a MODSEQ`() = changesAndDeletions(qresync = true)

    @Test
    fun `plain CONDSTORE reports flag changes and finds deletions by UID`() = changesAndDeletions(qresync = false)

    private fun changesAndDeletions(qresync: Boolean) = client(qresync).use { c ->
        repeat(4) { append(c, "Message $it") }
        val uids = allUids(c)
        val before = c.status("INBOX")

        client().use { other ->
            other.ensureFolder("Trash")
            other.setFlag("INBOX", listOf(uids[0]), Flags.Flag.SEEN, true)
            other.setFlag("INBOX", listOf(uids[1]), Flags.Flag.FLAGGED, true)
            other.move("INBOX", listOf(uids[2]), "Trash")
        }

        val changes = c.changesSince("INBOX", before.uidValidity, before.highestModSeq!!, uids)
        assertEquals(true to false, changes.flags[uids[0]])
        assertEquals(false to true, changes.flags[uids[1]])
        assertFalse("untouched message isn't reported", uids[3] in changes.flags)
        assertEquals(setOf(uids[2]), changes.vanished)

        // Nothing since the new MODSEQ.
        val after = c.status("INBOX")
        val none = c.changesSince("INBOX", after.uidValidity, after.highestModSeq!!, uids - uids[2])
        assertTrue(none.flags.isEmpty())
        assertTrue(none.vanished.isEmpty())
    }

    @Test
    fun `IDLE wakes up when another client adds mail`() = client().use { c ->
        c.status("INBOX")
        val adder = Thread {
            Thread.sleep(1_000)
            client().use { other -> append(other, "Pushed") }
        }.apply { start() }
        val started = System.currentTimeMillis()
        assertTrue(c.waitForChange("INBOX", 30_000))
        println("IDLE woke after ${System.currentTimeMillis() - started} ms")
        adder.join()
    }
}
