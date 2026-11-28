package io.github.gprot42.trupost.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ThreadSummaryTest {
    private val me = setOf("me@x.com")

    private fun thread(latestFrom: String, first: String = latestFrom, unsub: String? = null) = ThreadSummary(
        ThreadId("t"),
        MessageSummary(
            MessageId("m"), AccountId("a"), ThreadId("t"), EmailAddress(latestFrom), "", "s", "", Instant.EPOCH,
            isRead = true, isStarred = false, hasAttachments = false, listUnsubscribe = unsub,
        ),
        messageCount = 1, unreadCount = 0, firstSender = EmailAddress(first),
    )

    @Test
    fun `people are people`() {
        assertFalse(thread("alice@x.com").isUpdate(me))
        assertFalse(thread("information.desk.person@x.com").isUpdate(me)) // "info" must be the whole local part or a prefix segment
    }

    @Test
    fun `lists and automated senders are updates`() {
        assertTrue(thread("alice@x.com", unsub = "<mailto:u@x.com>").isUpdate(me))
        listOf("noreply@x.com", "no-reply@x.com", "notifications@x.com", "news@x.com", "billing@x.com", "orders+eu@x.com", "updates.mail@x.com")
            .forEach { assertTrue(it, thread(it).isUpdate(me)) }
    }

    @Test
    fun `my own reply is judged by who started the thread`() {
        assertFalse(thread("me@x.com", first = "alice@x.com").isUpdate(me))
        assertTrue(thread("me@x.com", first = "support@shop.test").isUpdate(me))
    }
}
