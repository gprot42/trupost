package com.example.mail.feature.inbox

import com.example.mail.core.model.Account
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.Provider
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
