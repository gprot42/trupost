package io.github.gprot42.trupost.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.assistant.Kind
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Stored mail → Assistant → Today strip and views, against a real (in-memory) database. */
@RunWith(AndroidJUnit4::class)
class AssistantPipelineTest {
    private lateinit var db: MailDatabase
    private lateinit var repo: AssistantRepository
    private val now = System.currentTimeMillis()
    private val day = 24L * 60 * 60 * 1000

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).allowMainThreadQueries().build()
        repo = AssistantRepository(db.assistantDao())
    }

    @After
    fun tearDown() = db.close()

    private suspend fun mail(id: String, from: String, subject: String, body: String, at: Long = now - 3_600_000) {
        db.messageDao().upsertWithLabels(
            listOf(MessageEntity(id, "a", "t-$id", id, from, null, "", subject, "", at, isRead = false, isStarred = false, hasAttachments = false)),
            listOf(MessageLabelEntity(id, "INBOX")),
        )
        db.messageDao().saveBody(MessageBodyEntity(id, null, body, now), emptyList())
    }

    private suspend fun seed() {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@x.com", null))
        mail("ship", "updates@northwind.test", "Your order has shipped", "Tracking 1Z999AA10123456784 · Arriving Thursday")
        mail("bill", "billing@power.test", "Your bill is ready", "Amount due €64.20. Due 2 December.")
        mail("chat", "alice@x.com", "Dinner?", "My flight was late, see you at 8.")
        mail("old", "orders@shop.test", "Thank you for your order", "Order total: £23.50", at = now - 40 * day)
    }

    @Test
    fun findsEachThingOnceAndFillsTheViews() = runTest {
        seed()
        assertEquals(3, repo.processPending())
        assertEquals(0, repo.processPending()) // already analysed

        assertEquals(listOf(Kind.PACKAGE), repo.observe(setOf(Kind.PACKAGE)).first().map { it.kind })
        assertEquals(setOf(Kind.BILL, Kind.RECEIPT), repo.observe(setOf(Kind.BILL, Kind.RECEIPT)).first().map { it.kind }.toSet())
        // Today: the package (recent, no date) is there; the 40-day-old receipt is not.
        val today = repo.observeToday(now).first()
        assertTrue(today.any { it.kind == Kind.PACKAGE })
        assertTrue(today.none { it.kind == Kind.RECEIPT })
    }

    @Test
    fun hiddenStaysHiddenAndNotCorrectStopsThatSender() = runTest {
        seed()
        repo.processPending()
        val pkg = repo.observe(setOf(Kind.PACKAGE)).first().single()
        repo.hide(pkg)
        assertTrue(repo.observe(setOf(Kind.PACKAGE)).first().isEmpty())

        val bill = repo.observe(setOf(Kind.BILL)).first().single()
        repo.notCorrect(bill)
        // A new bill from the same sender is no longer picked up.
        mail("bill2", "billing@power.test", "Your bill is ready", "Amount due €70.00. Due 2 January.")
        repo.processPending()
        assertTrue(repo.observe(setOf(Kind.BILL)).first().isEmpty())
    }
}
