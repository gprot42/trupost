package io.github.gprot42.trupost.feature.inbox

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Drafts, Sent, folders and the tabs are views of the inbox screen: back returns to the inbox before leaving. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class InboxBackTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var mailbox: Mailbox? = null
    private var filter: InboxFilter? = null
    private val actions = InboxActions(onSelectMailbox = { mailbox = it }, onFilter = { filter = it })

    private fun show(state: InboxUiState) {
        rule.setContent { MailTheme { InboxScreen(state, actions) } }
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun backFromDraftsGoesToTheInbox() {
        show(InboxUiState(loading = false, mailbox = Mailbox.DRAFTS))
        back()
        assertEquals(Mailbox.INBOX, mailbox)
        assertFalse(rule.activity.isFinishing)
    }

    @Test
    fun backFromTheUpdatesTabGoesToAll() {
        show(InboxUiState(loading = false, filter = InboxFilter.UPDATES))
        back()
        assertEquals(InboxFilter.ALL, filter)
        assertNull(mailbox)
    }

    @Test
    fun backFromTheInboxIsLeftToAndroid() {
        show(InboxUiState(loading = false))
        assertFalse(rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }
}
