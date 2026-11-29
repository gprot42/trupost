package io.github.gprot42.trupost.feature.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.designsystem.ScreenSizes
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.model.ThreadSummary
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class InboxScreenshotTest {

    private val me = Account(AccountId("gmail:you@example.com"), Provider.GMAIL, "you@example.com", null)
    private val work = Account(AccountId("gmail:work@example.com"), Provider.GMAIL, "work@example.com", null, needsReauth = true)
    private val now = Instant.parse("2026-11-24T12:00:00Z")

    private fun thread(id: String, from: EmailAddress, subject: String, snippet: String, minutesAgo: Long, unread: Int = 0, count: Int = 1, star: Boolean = false, files: Boolean = false) =
        ThreadSummary(
            ThreadId(id),
            MessageSummary(
                MessageId(id), me.id, ThreadId(id), from, "you@example.com", subject, snippet,
                now.minusSeconds(minutesAgo * 60), isRead = unread == 0, isStarred = star, hasAttachments = files,
            ),
            messageCount = count, unreadCount = unread, firstSender = from,
        )

    private val state = InboxUiState(
        loading = false,
        accounts = listOf(me, work),
        threads = listOf(
            thread("1", EmailAddress("u@northwind.example", "Northwind Shipping"), "Your order has shipped", "Tracking 1Z999AA10123456784 · Arriving Thursday by 8pm", 25, unread = 1),
            thread("2", EmailAddress("p@studio.example", "Priya Natarajan"), "Re: Design review notes", "Wednesday works. Let's review it together on Thursday morning.", 50, unread = 1, count = 3, files = true),
            thread("3", EmailAddress("a@example.com", "Alice Chen"), "Re: Dinner on Friday?", "Yes! See you there. I'll bring the book I borrowed.", 95, count = 2),
            thread("4", EmailAddress("t@skyways.example", "SkyWays"), "Your trip to Lisbon is confirmed", "Booking ref KX7Q2P · Fri 12 Dec, 07:40 → 10:15", 60 * 26, star = true),
            thread("5", EmailAddress("b@citypower.example", "City Power"), "Your November bill is ready", "Amount due €64.20 · Due 2 December", 60 * 30),
        ),
    )

    @Test fun inbox_light() = captureRoboImage("src/test/screenshots/inbox_light.png") {
        MailTheme(darkTheme = false) { InboxScreen(state, InboxActions()) }
    }

    @Test fun inbox_dark() = captureRoboImage("src/test/screenshots/inbox_dark.png") {
        MailTheme(darkTheme = true) { InboxScreen(state, InboxActions()) }
    }

    @Test fun welcome_light() = captureRoboImage("src/test/screenshots/welcome_light.png") {
        MailTheme(darkTheme = false) { InboxScreen(InboxUiState(loading = false, demoAvailable = true), InboxActions()) }
    }

    // ---- Sizes: the narrowest phones with large text, a foldable, tablets, a phone on its side ----

    /** On wide screens the app shows the conversation beside the list (ListDetailLayout); the same here. */
    @androidx.compose.runtime.Composable
    private fun BesideConversation() = io.github.gprot42.trupost.core.designsystem.component.ListDetailLayout(
        list = { InboxScreen(state, InboxActions()) },
        detail = {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.fillMaxSize().background(MailTheme.colors.paper),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) { androidx.compose.material3.Text("Conversation") }
        },
    )

    @Test
    @Config(qualifiers = ScreenSizes.SMALL_PHONE, fontScale = 1.3f)
    fun inbox_small_phone_large_text() = captureRoboImage("src/test/screenshots/inbox_small_font130.png") {
        MailTheme(darkTheme = false) { InboxScreen(state, InboxActions()) }
    }

    @Test
    @Config(qualifiers = ScreenSizes.SMALL_PHONE, fontScale = 2.0f)
    fun inbox_small_phone_largest_text() = captureRoboImage("src/test/screenshots/inbox_small_font200.png") {
        MailTheme(darkTheme = false) { InboxScreen(state, InboxActions()) }
    }

    @Test
    @Config(qualifiers = ScreenSizes.FOLDABLE_OPEN)
    fun inbox_foldable_open() = captureRoboImage("src/test/screenshots/inbox_foldable.png") {
        MailTheme(darkTheme = false) { BesideConversation() }
    }

    @Test
    @Config(qualifiers = ScreenSizes.TABLET_LANDSCAPE)
    fun inbox_tablet_landscape() = captureRoboImage("src/test/screenshots/inbox_tablet_landscape.png") {
        MailTheme(darkTheme = false) { BesideConversation() }
    }

    @Test
    @Config(qualifiers = ScreenSizes.TABLET_PORTRAIT)
    fun inbox_tablet_portrait() = captureRoboImage("src/test/screenshots/inbox_tablet_portrait.png") {
        MailTheme(darkTheme = false) { BesideConversation() }
    }

    @Test
    @Config(qualifiers = ScreenSizes.PHONE_LANDSCAPE)
    fun inbox_phone_landscape() = captureRoboImage("src/test/screenshots/inbox_phone_landscape.png") {
        MailTheme(darkTheme = false) { BesideConversation() }
    }
}
