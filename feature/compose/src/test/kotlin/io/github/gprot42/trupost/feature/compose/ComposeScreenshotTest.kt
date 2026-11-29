package io.github.gprot42.trupost.feature.compose

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.designsystem.ScreenSizes
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.DraftAttachment
import io.github.gprot42.trupost.core.model.Provider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ComposeScreenshotTest {
    private val accounts = listOf(
        Account(AccountId("a"), Provider.GMAIL, "you@example.com", null),
        Account(AccountId("b"), Provider.GMAIL, "work@example.com", null),
    )
    private val reply = ComposeUiState(
        loading = false,
        mode = ComposeMode.REPLY,
        accounts = accounts,
        from = AccountId("a"),
        to = "Priya Natarajan <priya@studio.example>",
        subject = "Re: Design review notes",
        body = "Sounds good, Thursday at 10 works.\n\nOn Nov 24, Priya Natarajan wrote:\n> Wednesday works.",
        attachments = listOf(DraftAttachment(1, "agenda.pdf", "application/pdf", 48_000, "/x")),
    )

    @Test fun reply_light() = captureRoboImage("src/test/screenshots/compose_reply_light.png") {
        MailTheme(darkTheme = false) { ComposeScreen(reply, ComposeActions(), autoFocus = false) }
    }

    @Test fun reply_dark_with_error() = captureRoboImage("src/test/screenshots/compose_error_dark.png") {
        MailTheme(darkTheme = true) {
            ComposeScreen(reply.copy(to = "", showCcBcc = true, error = ComposeError.NoRecipients), ComposeActions(), autoFocus = false)
        }
    }

    // ---- Sizes ----

    @Test
    @Config(qualifiers = ScreenSizes.SMALL_PHONE, fontScale = 1.3f)
    fun reply_small_phone_large_text() = captureRoboImage("src/test/screenshots/compose_small_font130.png") {
        MailTheme(darkTheme = false) { ComposeScreen(reply.copy(showCcBcc = true), ComposeActions(), autoFocus = false) }
    }

    @Test
    @Config(qualifiers = ScreenSizes.SMALL_PHONE, fontScale = 2.0f)
    fun reply_small_phone_largest_text() = captureRoboImage("src/test/screenshots/compose_small_font200.png") {
        MailTheme(darkTheme = false) { ComposeScreen(reply, ComposeActions(), autoFocus = false) }
    }

    @Test
    @Config(qualifiers = ScreenSizes.TABLET_LANDSCAPE)
    fun reply_tablet_landscape() = captureRoboImage("src/test/screenshots/compose_tablet_landscape.png") {
        MailTheme(darkTheme = false) { ComposeScreen(reply, ComposeActions(), autoFocus = false) }
    }

    @Test
    @Config(qualifiers = ScreenSizes.PHONE_LANDSCAPE)
    fun reply_phone_landscape() = captureRoboImage("src/test/screenshots/compose_phone_landscape.png") {
        MailTheme(darkTheme = false) { ComposeScreen(reply, ComposeActions(), autoFocus = false) }
    }
}
