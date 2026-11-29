package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.sync.OtherFiltersException
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ServerFilterAction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** The ManageSieve client against a stand-in server, the script the app writes, and how it changes the server. */
class SieveTest {
    private val me = "me@local.test"
    private val password = "test-password"
    private lateinit var server: FakeManageSieve

    @Before
    fun setUp() {
        server = FakeManageSieve(mapOf(me to password))
    }

    @After
    fun tearDown() = server.close()

    private fun <T> connected(block: (ManageSieveClient) -> T): T =
        ManageSieveClient("127.0.0.1", server.port, requireTls = false).use { c -> c.connect(me, password); block(c) }

    @Test
    fun `scripts go up, come back and can be switched on and removed`() {
        connected { c ->
            assertTrue("vacation" in c.extensions)
            assertEquals(emptyList<Pair<String, Boolean>>(), c.listScripts())
            val text = "# héllo \"quoted\"\r\nkeep;\r\n"
            c.putScript("mine", text)
            assertEquals(text, c.getScript("mine"))
            assertNull(c.getScript("nothing"))
            c.setActive("mine")
            assertEquals(listOf("mine" to true), c.listScripts())
            c.setActive("")
            c.deleteScript("mine")
            assertEquals(emptyList<Pair<String, Boolean>>(), c.listScripts())
        }
    }

    @Test
    fun `a wrong password is refused`() {
        ManageSieveClient("127.0.0.1", server.port, requireTls = false).use { c ->
            try {
                c.connect(me, "nope")
                throw AssertionError("expected refusal")
            } catch (_: SieveAuthException) {
            }
        }
    }

    @Test
    fun `encryption is required unless the account goes without`() {
        ManageSieveClient("127.0.0.1", server.port, requireTls = true).use { c ->
            try {
                c.connect(me, password)
                throw AssertionError("must not sign in without STARTTLS")
            } catch (e: SieveException) {
                assertTrue(e.message!!.contains("encryption"))
            }
        }
    }

    @Test
    fun `the script holds the reply and rules, and its settings read back`() {
        val ends = Instant.parse("2026-12-24T17:30:00Z").toEpochMilli()
        val settings = SieveSettings(
            vacation = SieveSettings.Vacation(enabled = true, subject = "Away", message = "Back on \"Monday\".\nThanks", endsAtMillis = ends),
            filters = listOf(
                SieveSettings.Filter(from = "shop@", subject = "", to = "", action = ServerFilterAction.MOVE, folder = "Receipts"),
                SieveSettings.Filter(from = "", subject = "digest", to = "list@", action = ServerFilterAction.READ),
            ),
        )
        val script = SieveScript.build(settings, server.extensions.toSet(), listOf(me))
        assertTrue(script.contains("""require ["vacation", "date", "relational", "fileinto", "imap4flags"];"""))
        assertTrue(script.contains("""vacation :days 1 :subject "Away" :addresses ["me@local.test"] "Back on \"Monday\".""" + "\r\nThanks\";"))
        assertTrue(script.contains("""currentdate :zone "+0000" :value "lt" "date" "2026-12-24""""))
        assertTrue(script.contains("""currentdate :zone "+0000" :value "lt" "time" "17:30:00""""))
        assertTrue(script.contains("if header :contains \"from\" \"shop@\" {\r\n    fileinto \"Receipts\";\r\n}"))
        val second = "elsif allof (header :contains \"subject\" \"digest\", header :contains [\"to\", \"cc\"] \"list@\") {"
        assertTrue(script.contains(second + "\r\n    addflag \"\\\\Seen\";"))
        assertEquals(settings, SieveScript.read(script))
        assertNull("someone else's script has no settings of ours", SieveScript.read("keep;"))
    }

    @Test
    fun `blocked senders go to Trash first, before the reply`() {
        val settings = SieveSettings(
            vacation = SieveSettings.Vacation(true, "", "Away", null),
            blocked = listOf("spam@x.example", "junk@y.example"),
            blockedFolder = "Trash",
        )
        val script = SieveScript.build(settings, server.extensions.toSet(), listOf(me))
        val block = script.indexOf("if address :is \"from\" [\"spam@x.example\", \"junk@y.example\"] {\r\n    fileinto \"Trash\";\r\n    stop;")
        assertTrue(block >= 0)
        assertTrue("blocked mail gets no out-of-office reply", block < script.indexOf("vacation :days"))
        assertEquals(settings, SieveScript.read(script))
    }

    @Test
    fun `a rule the server can't run is refused, not dropped`() {
        val settings = SieveSettings(filters = listOf(SieveSettings.Filter("a", "", "", ServerFilterAction.STAR)))
        try {
            SieveScript.build(settings, setOf("fileinto", "vacation"), emptyList())
            throw AssertionError("expected refusal")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("imap4flags"))
        }
    }

    @Test
    fun `turning the reply on and off keeps its words and leaves no active script`() {
        connected { c ->
            SieveUpdate.run(c, listOf(me)) { it.copy(vacation = SieveSettings.Vacation(true, "Away", "Back soon", null)) }
            assertEquals(SieveScript.NAME, server.active[me])
            SieveUpdate.run(c, listOf(me)) { it.copy(vacation = it.vacation!!.copy(enabled = false)) }
            assertNull("nothing to run: filtering is off", server.active[me])
            val kept = SieveScript.read(c.getScript(SieveScript.NAME))!!.vacation!!
            assertFalse(kept.enabled)
            assertEquals("Back soon", kept.message)
        }
    }

    @Test
    fun `filters made elsewhere keep running alongside ours`() {
        server.scripts[me] = linkedMapOf("webmail" to "require [\"fileinto\"];\r\nfileinto \"Old\";\r\n")
        server.active[me] = "webmail"
        connected { c ->
            SieveUpdate.run(c, listOf(me)) { it.copy(vacation = SieveSettings.Vacation(true, "", "Away", null)) }
            assertEquals(SieveScript.NAME, server.active[me])
            assertTrue(server.scripts[me]!![SieveScript.NAME]!!.contains("include :personal \"webmail\";"))
            // Switched off again: the webmail filters are what runs, as before.
            SieveUpdate.run(c, listOf(me)) { it.copy(vacation = it.vacation!!.copy(enabled = false)) }
            assertEquals("webmail", server.active[me])
        }
    }

    @Test
    fun `without include, other filters are never switched off silently`() {
        server.close()
        server = FakeManageSieve(mapOf(me to password), extensions = listOf("fileinto", "vacation"))
        server.scripts[me] = linkedMapOf("webmail" to "keep;\r\n")
        server.active[me] = "webmail"
        connected { c ->
            try {
                SieveUpdate.run(c, listOf(me)) { it.copy(vacation = SieveSettings.Vacation(true, "", "Away", null)) }
                throw AssertionError("expected refusal")
            } catch (e: OtherFiltersException) {
                assertEquals("webmail", e.name)
            }
            assertEquals("webmail", server.active[me])
        }
    }

    @Test
    fun `a script the server rejects is reported`() {
        server.close()
        server = FakeManageSieve(mapOf(me to password), extensions = listOf("fileinto"))
        connected { c ->
            try {
                SieveUpdate.run(c, listOf(me)) { it.copy(vacation = SieveSettings.Vacation(true, "", "Away", null)) }
                throw AssertionError("expected refusal")
            } catch (e: PermanentFailureException) {
                assertTrue(e.message!!.contains("vacation"))
            }
        }
    }
}
