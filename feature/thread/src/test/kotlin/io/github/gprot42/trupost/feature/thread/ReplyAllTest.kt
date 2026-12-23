package io.github.gprot42.trupost.feature.thread

import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.ThreadId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReplyAllTest {
    private val own = setOf("me@x.test", "alias@x.test")

    private fun message(from: String, to: String, cc: String = "") = MessageSummary(
        MessageId("1"), AccountId("a"), ThreadId("t"), EmailAddress(from), to, "Hi", "", Instant.EPOCH,
        isRead = true, isStarred = false, hasAttachments = false, cc = cc,
    )

    @Test
    fun `offered when someone else would get the reply`() {
        assertTrue("a mailing list", hasOthers(message("bo@x.test", "List <list@x.test>"), own))
        assertTrue(hasOthers(message("bo@x.test", "me@x.test", cc = "ana@x.test"), own))
    }

    @Test
    fun `not offered when it's only between two people`() {
        assertFalse(hasOthers(message("bo@x.test", "Me <ME@x.test>"), own))
        assertFalse("sent to an alias", hasOthers(message("bo@x.test", "alias@x.test"), own))
        assertFalse("your own message", hasOthers(message("me@x.test", "bo@x.test"), own))
        assertFalse("own addresses not loaded yet", hasOthers(message("bo@x.test", "list@x.test"), emptySet()))
    }
}
