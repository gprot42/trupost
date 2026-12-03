package io.github.gprot42.trupost.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.designsystem.component.BottomDock
import io.github.gprot42.trupost.core.designsystem.component.EmptyState
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.MessageRow
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.component.PrivacyShield
import io.github.gprot42.trupost.core.designsystem.component.TodayItem
import io.github.gprot42.trupost.core.designsystem.component.TodayKind
import io.github.gprot42.trupost.core.designsystem.component.TodayStrip
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reference images for the design system, in light, dark and 200% font.
 * Record with `./gradlew :core:designsystem:recordRoborazziDebug`; images land in src/test/screenshots.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ComponentsScreenshotTest {

    @Test fun gallery_light() = snap("gallery_light", dark = false)

    @Test fun gallery_dark() = snap("gallery_dark", dark = true)

    @Test fun gallery_font200() = snap("gallery_font200", dark = false, fontScale = 2f)

    /** The refresh compass, large, part-way through a pull (still: Robolectric doesn't run the animation). */
    @Test fun compass_spinner() = captureRoboImage("src/test/screenshots/compass_spinner.png") {
        Themed(dark = true) {
            androidx.compose.foundation.layout.Row(Modifier.background(MailTheme.colors.paper).padding(Space.l)) {
                io.github.gprot42.trupost.core.designsystem.component.CompassSpinner(size = 240.dp, progress = 0.35f)
                io.github.gprot42.trupost.core.designsystem.component.CompassSpinner(size = 48.dp, progress = 0.8f)
            }
        }
    }

    @Test fun empty_state_light() = captureRoboImage("src/test/screenshots/empty_state_light.png") {
        Themed(dark = false) {
            EmptyState(MailIcons.ShieldCheck, "Your mail, only on your phone", "Add an account to get started.") {
                Button(onClick = {}) { Text("Add account") }
            }
        }
    }

    private fun snap(name: String, dark: Boolean, fontScale: Float = 1f) =
        captureRoboImage("src/test/screenshots/$name.png") { Themed(dark, fontScale) { Gallery() } }
}

@Composable
private fun Themed(dark: Boolean, fontScale: Float = 1f, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        MailTheme(darkTheme = dark) {
            Column(Modifier.fillMaxSize().background(MailTheme.colors.paper)) { content() }
        }
    }
}

@Composable
private fun Gallery() {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        LargeTitle("Inbox", subtitle = "3 unread · 2 accounts")
        Notice("Sign in again to keep syncing work@example.com", tone = NoticeTone.Warning, actionLabel = "Sign in")
        TodayStrip(
            listOf(
                TodayItem(TodayKind.Package, "Arriving Thursday", "Wireless headphones · Northwind"),
                TodayItem(TodayKind.Travel, "Lisbon, Fri 07:40", "SW 214 · Booking KX7Q2P"),
                TodayItem(TodayKind.Bill, "€64.20 due 2 Dec", "City Power · Direct debit"),
            ),
            onClick = {},
        )
        MessageRow("Priya Natarajan", "Re: Design review notes", "Wednesday works. Let's review it together on Thursday morning.", "11:20", unread = true, messageCount = 3, hasAttachments = true, onClick = {})
        ListDivider()
        MessageRow("Alice Chen, me", "Re: Dinner on Friday?", "Yes! See you there. I'll bring the book I borrowed.", "10:05", unread = false, messageCount = 2, onClick = {})
        ListDivider()
        MessageRow("SkyWays", "Your trip to Lisbon is confirmed", "Booking ref KX7Q2P · Fri 12 Dec, 07:40 → 10:15", "Nov 23", unread = false, starred = true, onClick = {})
        MessageRow(
            "Rosa Lindqvist", "Photos from the crag", "Here's the wall, and the topo for next time.", "Nov 28",
            unread = true, picture = true, onClick = {},
        )
        PrivacyShield("Remote images blocked. Nothing could track that you opened this.", protectedState = true, actionLabel = "Load", modifier = Modifier.padding(horizontal = Space.l))
        BottomDock("Search mail", "Write a message", "Switch account", "Y", {}, {}, {}, accountNeedsAttention = true)
    }
}

