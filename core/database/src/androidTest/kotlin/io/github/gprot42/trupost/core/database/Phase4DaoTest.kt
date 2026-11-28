package io.github.gprot42.trupost.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.database.entity.SenderEntity
import io.github.gprot42.trupost.core.database.entity.SnoozeEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase4DaoTest {
    private lateinit var db: MailDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun m(id: String, thread: String, from: String, at: Long, unsub: String? = null) =
        MessageEntity(id, "a", thread, id, from, null, "", "s-$id", "", at, isRead = false, isStarred = false, hasAttachments = false, listUnsubscribe = unsub)

    private suspend fun seed() {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@x.com", null))
        db.messageDao().upsertWithLabels(
            listOf(
                m("1", "known", "Friend@x.com", 100),
                m("2", "stranger", "new@y.com", 200),
                m("3", "replied", "other@y.com", 300),
                m("4", "replied", "me@x.com", 310),
                m("5", "news", "news@list.test", 400, unsub = "<mailto:u@list.test>"),
                m("6", "news", "news@list.test", 410, unsub = "<mailto:u@list.test>"),
            ),
            listOf(
                MessageLabelEntity("1", "INBOX"), MessageLabelEntity("2", "INBOX"), MessageLabelEntity("3", "INBOX"),
                MessageLabelEntity("4", "SENT"), MessageLabelEntity("5", "INBOX"), MessageLabelEntity("6", "INBOX"),
            ),
        )
        db.rulesDao().upsertSender(SenderEntity("friend@x.com", SenderEntity.ALLOWED))
    }

    private suspend fun threads(screen: Int) = db.messageDao().observeThreadsWithLabel("INBOX", null, screen).first().map { it.message.threadId }

    @Test
    fun screenerSplitsInboxByAllowedSendersAndYourReplies() = runTest {
        seed()
        assertEquals(listOf("news", "replied", "stranger", "known"), threads(0))
        assertEquals(listOf("replied", "known"), threads(1)) // allowed sender, or you replied
        assertEquals(listOf("news", "stranger"), threads(2))
        db.rulesDao().allowAutomatically("news@list.test")
        assertEquals(listOf("stranger"), threads(2))
    }

    @Test
    fun wokenSnoozeSortsToTheTopAndPendingIsListed() = runTest {
        seed()
        db.rulesDao().upsertSnooze(SnoozeEntity("known", "a", untilMillis = 50, state = SnoozeEntity.STATE_WOKEN, wokeAtMillis = 1_000))
        assertEquals("known", threads(0).first())

        db.rulesDao().upsertSnooze(SnoozeEntity("stranger", "a", untilMillis = 5_000))
        assertEquals(listOf("stranger"), db.messageDao().observeSnoozed().first().map { it.message.threadId })
        assertEquals(listOf("stranger"), db.rulesDao().dueSnoozes(now = 6_000).map { it.threadId })
        assertEquals(emptyList<String>(), db.rulesDao().dueSnoozes(now = 4_000).map { it.threadId })
    }

    @Test
    fun subscriptionsGroupBySenderAndHideUnsubscribed() = runTest {
        seed()
        val subs = db.messageDao().observeSubscriptions().first()
        assertEquals(listOf("news@list.test" to 2), subs.map { it.fromAddress to it.messageCount })
        db.rulesDao().upsertSender(SenderEntity("news@list.test", unsubscribedAtMillis = 1))
        assertEquals(0, db.messageDao().observeSubscriptions().first().size)
    }

    @Test
    fun automaticAllowNeverOverridesABlock() = runTest {
        seed()
        db.rulesDao().upsertSender(SenderEntity("new@y.com", SenderEntity.BLOCKED))
        db.rulesDao().allowAutomatically("new@y.com")
        assertEquals(SenderEntity.BLOCKED, db.rulesDao().sender("new@y.com")?.decision)
    }

    @Test
    fun automaticAllowFillsInSendersWithNoDecision() = runTest {
        seed()
        db.rulesDao().upsertSender(SenderEntity("news@list.test", decision = null, unsubscribedAtMillis = 5))
        db.rulesDao().allowAutomatically("news@list.test")
        val s = db.rulesDao().sender("news@list.test")!!
        assertEquals(SenderEntity.ALLOWED, s.decision)
        assertEquals(5L, s.unsubscribedAtMillis) // other fields untouched
    }

    @Test
    fun scheduledSendCanBeCancelledOrSent() = runTest {
        seed()
        val d = db.draftDao()
        d.upsert(DraftEntity(id = "d", accountId = "a", toLine = "x@x.com", updatedAtMillis = 0))
        assertEquals(1, d.markScheduled("d", sendAt = 9_000, now = 1))
        assertEquals(0, d.markQueued("d", sendAt = 2, now = 2)) // not a draft any more
        assertEquals(1, d.cancelScheduled("d"))
        d.markScheduled("d", sendAt = 9_000, now = 1)
        assertEquals(1, d.markSending("d"))
        assertEquals(0, d.cancelScheduled("d"))
    }
}
