package io.github.gprot42.trupost.feature.inbox

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Drafts, Sent, folders and the tabs are views of the inbox screen: back returns to the inbox before leaving. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class InboxBackTest {
    private var mailbox: Mailbox? = null
    private var filter: InboxFilter? = null
    private val actions = InboxActions(onSelectMailbox = { mailbox = it }, onFilter = { filter = it })

    private fun show(state: InboxUiState): ComponentActivity {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MailTheme { InboxScreen(state, actions) } }
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun ComponentActivity.back() {
        onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun backFromDraftsGoesToTheInbox() {
        val activity = show(InboxUiState(loading = false, mailbox = Mailbox.DRAFTS))
        activity.back()
        assertEquals(Mailbox.INBOX, mailbox)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun backFromTheUpdatesTabGoesToAll() {
        show(InboxUiState(loading = false, filter = InboxFilter.UPDATES)).back()
        assertEquals(InboxFilter.ALL, filter)
        assertNull(mailbox)
    }

    @Test
    fun backFromTheInboxIsLeftToAndroid() {
        assertFalse(show(InboxUiState(loading = false)).onBackPressedDispatcher.hasEnabledCallbacks())
    }
}
