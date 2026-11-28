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
}
