package io.github.gprot42.trupost.feature.inbox

import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxStateTest {

    private fun account(email: String, reauth: Boolean = false) =
        Account(AccountId("gmail:$email"), Provider.GMAIL, email, null, needsReauth = reauth)

    @Test
    fun `starts loading with no accounts`() {
        val s = InboxUiState()
        assertTrue(s.loading)
        assertFalse(s.hasAccounts)
    }

    @Test
    fun `lists only accounts that need sign in`() {
        val s = InboxUiState(loading = false, accounts = listOf(account("a@x.com"), account("b@x.com", reauth = true)))
        assertTrue(s.hasAccounts)
        assertEquals(listOf("b@x.com"), s.reauthEmails)
    }

    @Test
    fun `packages, travel and bills are only listed while Today cards are on, and then last`() {
        val off = listedMailboxes(screener = false, todayCards = false)
        assertEquals(listOf(Mailbox.INBOX, Mailbox.SNOOZED, Mailbox.STARRED, Mailbox.DRAFTS, Mailbox.SENT, Mailbox.ARCHIVE, Mailbox.SPAM, Mailbox.TRASH), off)
        val on = listedMailboxes(screener = true, todayCards = true)
        assertEquals(listOf(Mailbox.PACKAGES, Mailbox.TRAVEL, Mailbox.RECEIPTS), on.takeLast(3))
        assertEquals(Mailbox.SCREENER, on[1])
    }
}
