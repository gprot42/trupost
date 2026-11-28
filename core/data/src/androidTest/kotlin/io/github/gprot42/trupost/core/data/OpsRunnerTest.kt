package io.github.gprot42.trupost.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SearchFilters
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.SyncResult
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class OpsRunnerTest {
    private lateinit var db: MailDatabase
    private val engine = FakeEngine()
    private lateinit var runner: OpsRunner

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java)
            .allowMainThreadQueries().build()
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.GMAIL, "me@x.com", null))
        runner = OpsRunner(db.pendingOpDao(), db.accountDao(), EngineRegistry(setOf(engine)))
    }

    @After
    fun tearDown() = db.close()

    private suspend fun op(kind: String, vararg ids: String) =
        db.pendingOpDao().enqueue(PendingOpEntity(accountId = "a", kind = kind, removeLabels = "INBOX", createdAtMillis = 0), ids.toList())

    @Test
    fun appliesInOrderAndClearsQueue() = runTest {
        op("MODIFY", "m1"); op("TRASH", "m2"); op("UNTRASH", "m2")
        assertFalse(runner.drainAll())
        assertEquals(listOf("Modify", "Trash", "Untrash"), engine.applied.map { it::class.simpleName })
        assertTrue(db.pendingOpDao().forAccount("a").isEmpty())
    }

    @Test
    fun transientFailureStopsAndKeepsOrder() = runTest {
        op("MODIFY", "m1"); op("TRASH", "m2")
        engine.failWith = IOException("offline")
        assertTrue(runner.drainAll())
        assertEquals(2, db.pendingOpDao().forAccount("a").size)
        assertEquals(1, db.pendingOpDao().forAccount("a").first().attempts)

        engine.failWith = null
        assertFalse(runner.drainAll())
        assertEquals(listOf("Modify", "Trash"), engine.applied.map { it::class.simpleName })
    }

    @Test
    fun permanentFailureDropsOnlyThatOp() = runTest {
        op("MODIFY", "m1"); op("TRASH", "m2")
        engine.failOnce = PermanentFailureException("404")
        assertFalse(runner.drainAll())
        assertEquals(listOf("Trash"), engine.applied.map { it::class.simpleName })
        assertTrue(db.pendingOpDao().forAccount("a").isEmpty())
    }

    @Test
    fun reauthMarksAccountAndKeepsOps() = runTest {
        op("MODIFY", "m1")
        engine.failWith = ReauthRequiredException(io.github.gprot42.trupost.core.model.AccountId("a"))
        assertFalse(runner.drainAll())
        assertTrue(db.accountDao().get("a")!!.needsReauth)
        assertEquals(1, db.pendingOpDao().forAccount("a").size)
    }

    open class FakeEngine : MailEngine {
        override val provider = Provider.GMAIL
        val applied = mutableListOf<PendingOp>()
        var failWith: Exception? = null
        var failOnce: Exception? = null
        override suspend fun apply(account: Account, op: PendingOp) {
            failOnce?.let { failOnce = null; throw it }
            failWith?.let { throw it }
            applied += op
        }
        override suspend fun initialSync(account: Account, window: Duration) = Unit
        override suspend fun deltaSync(account: Account, window: java.time.Duration) = SyncResult(0, 0, null)
        override suspend fun fetchBody(account: Account, messageId: MessageId) = Unit
        override suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray = ByteArray(0)
        override suspend fun send(account: Account, message: OutgoingMessage) = Unit
        override suspend fun search(account: Account, query: String, filters: SearchFilters) = emptyList<MessageId>()
    }
}
