package io.github.gprot42.trupost.providers.jmap

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.PendingOp
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.util.UUID

/**
 * The JMAP engine against a real JMAP server (Stalwart), with two users on the test domain trupost.test. Runs only
 * when the instrumentation is given the users' password (jmapPassword); the server is reached at jmapSession.
 * The server advertises https://mail.trupost.test, so requests there are sent to the session's host instead.
 */
@RunWith(AndroidJUnit4::class)
class JmapLiveServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val password: String? = args.getString("jmapPassword")
    private val session: String = args.getString("jmapSession") ?: "http://10.0.2.2:18080/jmap/session"
    private lateinit var db: MailDatabase
    private lateinit var engine: JmapEngine
    private val alice = Account(AccountId("jmap:alice@trupost.test"), Provider.JMAP, "alice@trupost.test", "Alice")

    private val tokens = object : TokenStore {
        override suspend fun put(accountId: String, secret: String) = Unit
        override suspend fun get(accountId: String): String? = password
        override suspend fun remove(accountId: String) = Unit
    }

    @Before
    fun setUp() = runBlocking {
        assumeTrue("no jmapPassword given: live JMAP test skipped", password != null)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).build()
        val config = JmapConfig(session, alice.email, bearer = false)
        db.accountDao().insertIfAbsent(AccountEntity(alice.id.value, Provider.JMAP, alice.email, "Alice", serverConfig = config.toJson()))
        engine = JmapEngine(db.accountDao(), db.messageDao(), db.pendingOpDao(), db.folderStateDao(), tokens)
        val target = okhttp3.HttpUrl.Builder().scheme("http").host(java.net.URI(session).host).port(java.net.URI(session).port).build()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val routed = if (url.host == "mail.trupost.test") url.newBuilder().scheme(target.scheme).host(target.host).port(target.port).build() else url
            chain.proceed(chain.request().newBuilder().url(routed).build())
        }.readTimeout(Duration.ofMinutes(2)).build()
        engine.clientFor = { c, s -> JmapClient(c, s, http) }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    /** Syncs until [found] says what it waits for has arrived (delivery takes a moment). */
    private suspend fun syncUntil(found: suspend () -> Boolean) {
        repeat(20) {
            engine.deltaSync(alice, Duration.ofDays(30))
            if (found()) return
            delay(1_000)
        }
        throw AssertionError("not there after 20 syncs")
    }

    private suspend fun bySubject(subject: String) = db.messageDao().forExport(alice.id.value, null).firstOrNull { it.subject == subject }

    @Test
    fun sendSyncReadFlagMoveSearchAndPush() = runBlocking {
        val tag = UUID.randomUUID().toString().take(8)
        val subject = "JMAP live $tag"
        engine.initialSync(alice, Duration.ofDays(30))

        // Sending to yourself: it is submitted, filed in Sent, and arrives in the inbox.
        engine.send(alice, OutgoingMessage(from = EmailAddress(alice.email, "Alice"), to = listOf(EmailAddress(alice.email)), subject = subject, body = "Body word zebra$tag"))
        syncUntil { db.messageDao().forExport(alice.id.value, SystemLabels.INBOX).any { it.subject == subject } }
        assertTrue(db.messageDao().forExport(alice.id.value, SystemLabels.SENT).any { it.subject == subject })
        val inbox = db.messageDao().forExport(alice.id.value, SystemLabels.INBOX).first { it.subject == subject }
        assertFalse(inbox.isRead)

        // The body, and the original.
        engine.fetchBody(alice, MessageId(inbox.id))
        assertTrue(db.messageDao().getWithDetails(inbox.id)!!.body!!.plainText!!.contains("zebra$tag"))
        assertNotNull(engine.rawMessage(alice, MessageId(inbox.id)))

        // Read and starred on the server, then back.
        engine.apply(alice, PendingOp.Modify(listOf(MessageId(inbox.id)), addLabels = setOf(SystemLabels.STARRED), removeLabels = setOf(SystemLabels.UNREAD)))
        syncUntil { bySubjectIn(SystemLabels.INBOX, subject)?.let { it.isRead && it.isStarred } == true }

        // Archive, then to Trash and back.
        engine.apply(alice, PendingOp.Modify(listOf(MessageId(inbox.id)), addLabels = setOf(SystemLabels.ARCHIVE), removeLabels = setOf(SystemLabels.INBOX)))
        syncUntil { bySubjectIn(SystemLabels.ARCHIVE, subject) != null && bySubjectIn(SystemLabels.INBOX, subject) == null }
        engine.apply(alice, PendingOp.Trash(listOf(MessageId(inbox.id))))
        syncUntil { bySubjectIn(SystemLabels.TRASH, subject) != null }
        engine.apply(alice, PendingOp.Untrash(listOf(MessageId(inbox.id))))
        syncUntil { bySubjectIn(SystemLabels.INBOX, subject) != null }

        // Server search, with a filter.
        val hits = engine.search(alice, "zebra$tag", SearchFilters(starred = true))
        assertTrue(hits.isNotEmpty())

        // Push: another message makes the event source fire.
        val pushed = async { withTimeout(30_000) { engine.inboxChanges(alice).first() } }
        delay(2_000)
        engine.send(alice, OutgoingMessage(from = EmailAddress(alice.email), to = listOf(EmailAddress(alice.email)), subject = "$subject push", body = "x"))
        pushed.await()

        // Drafts on the server: saved, listed, read back, replaced, deleted; never shown as mail.
        val draft = engine.saveDraft(alice, OutgoingMessage(EmailAddress(alice.email), listOf(EmailAddress(alice.email)), subject = "Draft $tag", body = "half"), null)!!
        assertTrue(engine.listDrafts(alice)!!.any { it.remoteId == draft.remoteId })
        assertTrue(String(engine.fetchDraft(alice, draft.remoteId)!!).contains("Draft $tag"))
        val second = engine.saveDraft(alice, OutgoingMessage(EmailAddress(alice.email), listOf(EmailAddress(alice.email)), subject = "Draft $tag v2", body = "more"), draft.remoteId)!!
        assertFalse(engine.listDrafts(alice)!!.any { it.remoteId == draft.remoteId })
        engine.deleteDraft(alice, second.remoteId)
        assertFalse(engine.listDrafts(alice)!!.any { it.remoteId == second.remoteId })

        // Out-of-office.
        engine.setAutoReply(alice, io.github.gprot42.trupost.core.sync.AutoReply(true, "Away $tag", "Back soon.", null))
        assertEquals("Away $tag", engine.autoReply(alice).subject)
        engine.setAutoReply(alice, io.github.gprot42.trupost.core.sync.AutoReply(false, "", "", null))
        assertFalse(engine.autoReply(alice).enabled)
    }

    private suspend fun bySubjectIn(label: String, subject: String) =
        db.messageDao().forExport(alice.id.value, label).firstOrNull { it.subject == subject }
}
