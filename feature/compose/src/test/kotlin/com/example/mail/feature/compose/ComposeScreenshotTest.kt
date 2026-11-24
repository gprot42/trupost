package com.example.mail.feature.compose

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.mail.core.designsystem.theme.MailTheme
import com.example.mail.core.model.Account
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.DraftAttachment
import com.example.mail.core.model.Provider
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
}
