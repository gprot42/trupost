package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.model.AccountId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SortRuleTest {
    private fun message(
        from: String = "news@shop.example",
        name: String? = "Shop News",
        subject: String = "Weekly deals",
        to: String = "me@example.org",
        cc: String = "",
        account: String = "a1",
    ) = MessageEntity(
        id = "m", accountId = account, threadId = "t", remoteId = "r", fromAddress = from, fromName = name, toLine = to,
        subject = subject, snippet = "", receivedAtMillis = 0, isRead = false, isStarred = false, hasAttachments = false, ccLine = cc,
    )

    @Test
    fun `conditions match parts of the sender, subject or recipients, in any case`() {
        assertTrue(SortRule(fromContains = "SHOP.example", action = SortAction.ARCHIVE).matches(message()))
        assertTrue(SortRule(fromContains = "shop news", action = SortAction.ARCHIVE).matches(message()))
        assertTrue(SortRule(subjectContains = "deals", action = SortAction.READ).matches(message()))
        assertTrue(SortRule(toContains = "list@groups.example", action = SortAction.READ).matches(message(cc = "list@groups.example")))
    }

    @Test
    fun `every filled-in condition has to match`() {
        val rule = SortRule(fromContains = "shop", subjectContains = "invoice", action = SortAction.STAR)
        assertFalse(rule.matches(message()))
        assertTrue(rule.matches(message(subject = "Your invoice")))
    }

    @Test
    fun `a rule for one account ignores mail in the others, and a rule without conditions matches nothing`() {
        val rule = SortRule(accountId = AccountId("a1"), fromContains = "shop", action = SortAction.ARCHIVE)
        assertTrue(rule.matches(message(account = "a1")))
        assertFalse(rule.matches(message(account = "a2")))
        assertFalse(SortRule(fromContains = "  ", action = SortAction.ARCHIVE).matches(message()))
    }

    @Test
    fun `moving and labelling need an account and a folder before the rule can be saved`() {
        assertFalse(SortRule(fromContains = "shop", action = SortAction.MOVE).isValid)
        assertFalse(SortRule(accountId = AccountId("a1"), fromContains = "shop", action = SortAction.MOVE).isValid)
        assertTrue(SortRule(accountId = AccountId("a1"), fromContains = "shop", action = SortAction.MOVE, target = "folder:Shopping").isValid)
        assertTrue(SortRule(fromContains = "shop", action = SortAction.ARCHIVE).isValid)
        assertFalse(SortRule(action = SortAction.ARCHIVE).isValid)
    }
}
