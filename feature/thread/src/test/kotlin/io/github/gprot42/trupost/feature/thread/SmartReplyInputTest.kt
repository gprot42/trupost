package io.github.gprot42.trupost.feature.thread

import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageBody
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.ThreadId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class SmartReplyInputTest {
    private val me = "me@x.test"
    private val own = setOf(me)

    private fun msg(from: String, text: String?, at: Long, list: String? = null) = MessageDetail(
        summary = MessageSummary(
            id = MessageId("m$at"), accountId = AccountId("a"), threadId = ThreadId("t"),
            from = EmailAddress(from), to = me, subject = "Hi", snippet = text.orEmpty().take(40),
            receivedAt = Instant.ofEpochMilli(at), isRead = true, isStarred = false, hasAttachments = false,
            listUnsubscribe = list,
        ),
        body = text?.let { MessageBody(html = null, plainText = it) },
        attachments = emptyList(),
    )

    @Test
    fun `a person's latest message gives the conversation`() {
        val turns = SmartReplyInput.turns(listOf(msg(me, "Dinner Friday?", 1), msg("alice@x.test", "Yes! 7pm works.", 2)), own)!!
        assertEquals(listOf(true, false), turns.map { it.fromMe })
        assertEquals("Yes! 7pm works.", turns.last().text)
    }

    @Test
    fun `no suggestions when you wrote last, for newsletters, or for automated senders`() {
        assertNull(SmartReplyInput.turns(listOf(msg("alice@x.test", "Hi", 1), msg(me, "Hello", 2)), own))
        assertNull(SmartReplyInput.turns(listOf(msg("news@shop.test", "Sale", 1)), own))
        assertNull(SmartReplyInput.turns(listOf(msg("bob@shop.test", "Sale", 1, list = "<https://u.test>")), own))
    }

    @Test
    fun `no suggestions until the body is loaded`() {
        assertNull(SmartReplyInput.turns(listOf(msg("alice@x.test", null, 1)), own))
    }

    @Test
    fun `quoted history and signature are dropped`() {
        val text = "Sounds good, see you then.\n\n-- \nAlice\n\nOn Mon, Bob wrote:\n> Are we on?"
        assertEquals("Sounds good, see you then.", SmartReplyInput.newText(msg("alice@x.test", text, 1)))
        val quoted = "Sure thing.\nOn Mon 3 Nov, Bob <b@x.test> wrote:\n> lunch?"
        assertEquals("Sure thing.", SmartReplyInput.newText(msg("alice@x.test", quoted, 1)))
    }
}
