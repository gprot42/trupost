package io.github.gprot42.trupost.core.database

import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.entity.AccountEntity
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
import kotlin.time.measureTimedValue

/** A 50,000-message mailbox: the inbox and search queries must stay fast enough for a smooth UI. */
@RunWith(AndroidJUnit4::class)
class LargeMailboxTest {
    private lateinit var db: MailDatabase

    @Before
    fun setUp() {
        // File-backed (not in-memory) so timings resemble the real app.
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("large-test.db")
        db = Room.databaseBuilder(ctx, MailDatabase::class.java, "large-test.db").build()
    }

    @After
    fun tearDown() {
        db.close()
        ApplicationProvider.getApplicationContext<android.content.Context>().deleteDatabase("large-test.db")
    }

    @Test
    fun fiftyThousandMessages() = runTest {
        db.accountDao().insertIfAbsent(AccountEntity("a", Provider.IMAP, "me@x.com", null))
        val dao = db.messageDao()
        val total = 50_000
        (0 until total).chunked(1_000).forEach { chunk ->
            dao.upsertWithLabels(
                chunk.map { i ->
                    MessageEntity(
                        "m$i", "a", "t${i / 3}", "r$i", "sender${i % 900}@example.com", "Sender ${i % 900}", "me@x.com",
                        "Subject number $i about topic ${i % 37}", "Preview text for message $i", 1_700_000_000_000L + i * 60_000L,
                        isRead = i % 5 != 0, isStarred = i % 50 == 0, hasAttachments = false,
                    )
                },
                chunk.flatMap { i -> listOfNotNull(MessageLabelEntity("m$i", "INBOX").takeIf { i % 4 != 0 }, MessageLabelEntity("m$i", "UNREAD").takeIf { i % 5 == 0 }) },
            )
        }

        // Warm up once (first query compiles statements and fills the page cache), then measure.
        dao.observeThreadsWithLabel("INBOX").first()
        val (inbox, inboxTime) = measureTimedValue { dao.observeThreadsWithLabel("INBOX").first() }
        val (screened, screenTime) = measureTimedValue { dao.observeThreadsWithLabel("INBOX", null, screen = 1).first() }
        val (found, searchTime) = measureTimedValue { dao.searchLocal("\"topic\"* \"12\"*") }
        Log.i("LargeMailbox", "inbox ${inboxTime.inWholeMilliseconds} ms, screened ${screenTime.inWholeMilliseconds} ms, search ${searchTime.inWholeMilliseconds} ms")

        assertEquals(500, inbox.size) // the list shows the newest 500 conversations
        assertTrue(found.isNotEmpty())
        assertTrue("inbox query took $inboxTime", inboxTime.inWholeMilliseconds < 300)
        assertTrue("screened inbox query took $screenTime", screenTime.inWholeMilliseconds < 400)
        assertTrue("search took $searchTime", searchTime.inWholeMilliseconds < 150)
        assertTrue(screened.size <= 500)
    }
}
