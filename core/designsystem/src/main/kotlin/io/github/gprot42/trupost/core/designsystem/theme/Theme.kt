package io.github.gprot42.trupost.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** A foreground/background pair for small tinted surfaces (chips, Today cards). */
@Immutable
data class Tint(val content: Color, val container: Color)

/** Colours Material's ColorScheme has no slot for. */
@Immutable
data class MailColors(
    val paper: Color,
    val divider: Color,
    val unread: Color,
    val packages: Tint,
    val travel: Tint,
    val bills: Tint,
    val protection: Tint,
    /** Email bodies are authored for white; they sit on a white "sheet" unless shown dark (then the surface). */
    val sheet: Color,
)

private fun c(argb: Long) = Color(argb)

private val LightScheme: ColorScheme = with(Palette.Light) {
    lightColorScheme(
        primary = c(lagoon), onPrimary = c(onLagoon),
        primaryContainer = c(lagoonContainer), onPrimaryContainer = c(onLagoonContainer),
        secondary = c(inkMuted), onSecondary = c(surface),
        secondaryContainer = c(surfaceVariant), onSecondaryContainer = c(ink),
        tertiary = c(amber), onTertiary = c(surface),
        background = c(paper), onBackground = c(ink),
        surface = c(paper), onSurface = c(ink),
        surfaceVariant = c(surfaceVariant), onSurfaceVariant = c(inkMuted),
        surfaceContainerLowest = c(surface), surfaceContainerLow = c(surface),
        surfaceContainer = c(surfaceVariant), surfaceContainerHigh = c(surfaceVariant),
        surfaceContainerHighest = c(surfaceVariant),
        outline = c(outline), outlineVariant = c(divider),
        error = c(error), errorContainer = c(errorContainer), onErrorContainer = c(onErrorContainer),
        tertiaryContainer = c(amberContainer), onTertiaryContainer = c(amber),
        // Snackbars and other inverse surfaces; leaving these unset falls back to Material's purple.
        inverseSurface = c(ink), inverseOnSurface = c(paper), inversePrimary = c(Palette.Dark.lagoon),
        surfaceTint = c(lagoon),
    )
}

private val DarkScheme: ColorScheme = with(Palette.Dark) {
    darkColorScheme(
        primary = c(lagoon), onPrimary = c(onLagoon),
        primaryContainer = c(lagoonContainer), onPrimaryContainer = c(onLagoonContainer),
        secondary = c(inkMuted), onSecondary = c(paper),
        secondaryContainer = c(surfaceVariant), onSecondaryContainer = c(ink),
        tertiary = c(amber), onTertiary = c(paper),
        background = c(paper), onBackground = c(ink),
        surface = c(paper), onSurface = c(ink),
        surfaceVariant = c(surfaceVariant), onSurfaceVariant = c(inkMuted),
        surfaceContainerLowest = c(paper), surfaceContainerLow = c(surface),
        surfaceContainer = c(surface), surfaceContainerHigh = c(surfaceVariant),
        surfaceContainerHighest = c(surfaceVariant),
        outline = c(outline), outlineVariant = c(divider),
        error = c(error), errorContainer = c(errorContainer), onErrorContainer = c(onErrorContainer),
        tertiaryContainer = c(amberContainer), onTertiaryContainer = c(amber),
        inverseSurface = c(ink), inverseOnSurface = c(paper), inversePrimary = c(Palette.Light.lagoon),
        surfaceTint = c(lagoon),
    )
}

private val TokyoScheme: ColorScheme = with(Palette.Tokyo) {
    darkColorScheme(
        primary = c(lagoon), onPrimary = c(onLagoon),
        primaryContainer = c(lagoonContainer), onPrimaryContainer = c(onLagoonContainer),
        secondary = c(inkMuted), onSecondary = c(paper),
        secondaryContainer = c(surfaceVariant), onSecondaryContainer = c(ink),
        tertiary = c(amber), onTertiary = c(paper),
        background = c(paper), onBackground = c(ink),
        surface = c(paper), onSurface = c(ink),
        surfaceVariant = c(surfaceVariant), onSurfaceVariant = c(inkMuted),
        surfaceContainerLowest = c(paper), surfaceContainerLow = c(surface),
        surfaceContainer = c(surface), surfaceContainerHigh = c(surfaceVariant),
        surfaceContainerHighest = c(surfaceVariant),
        outline = c(outline), outlineVariant = c(divider),
        error = c(error), errorContainer = c(errorContainer), onErrorContainer = c(onErrorContainer),
        tertiaryContainer = c(amberContainer), onTertiaryContainer = c(amber),
        inverseSurface = c(ink), inverseOnSurface = c(paper), inversePrimary = c(inverseAccent),
        surfaceTint = c(lagoon),
    )
}

private val LightMail = with(Palette.Light) {
    MailColors(
        paper = c(paper), divider = c(divider), unread = c(lagoon),
        packages = Tint(c(amber), c(amberContainer)),
        travel = Tint(c(indigo), c(indigoContainer)),
        bills = Tint(c(rose), c(roseContainer)),
        protection = Tint(c(green), c(greenContainer)),
        sheet = Color.White,
    )
}

private val DarkMail = with(Palette.Dark) {
    MailColors(
        paper = c(paper), divider = c(divider), unread = c(lagoon),
        packages = Tint(c(amber), c(amberContainer)),
        travel = Tint(c(indigo), c(indigoContainer)),
        bills = Tint(c(rose), c(roseContainer)),
        protection = Tint(c(green), c(greenContainer)),
        sheet = Color.White,
    )
}

private val TokyoMail = with(Palette.Tokyo) {
    MailColors(
        paper = c(paper), divider = c(divider), unread = c(lagoon),
        packages = Tint(c(amber), c(amberContainer)),
        travel = Tint(c(indigo), c(indigoContainer)),
        bills = Tint(c(rose), c(roseContainer)),
        protection = Tint(c(green), c(greenContainer)),
        sheet = Color.White,
    )
}

private val LocalMailColors = staticCompositionLocalOf { LightMail }

val MailShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Spacing scale (4dp grid). Use these instead of ad-hoc dp values. */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** Horizontal inset for list content; matches the large title. */
    val gutter = 20.dp
}

/** Motion durations (ms). Short for state changes, medium for sheets and expansions. */
object Motion {
    const val SHORT = 150
    const val MEDIUM = 250
}

/** The colour sets the app can wear. */
enum class MailLook(val isDark: Boolean) { LIGHT(false), DARK(true), TOKYO_MIDNIGHT(true) }

/**
 * The app's own identity is the default. Wallpaper-based dynamic colour is deliberately not used:
 * it would make the app look like every other Material app on the device.
 */
@Composable
fun MailTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    look: MailLook = if (darkTheme) MailLook.DARK else MailLook.LIGHT,
    content: @Composable () -> Unit,
) {
    val (scheme, mail) = when (look) {
        MailLook.LIGHT -> LightScheme to LightMail
        MailLook.DARK -> DarkScheme to DarkMail
        MailLook.TOKYO_MIDNIGHT -> TokyoScheme to TokyoMail
    }
    CompositionLocalProvider(LocalMailColors provides mail) {
        MaterialTheme(colorScheme = scheme, typography = MailTypography, shapes = MailShapes, content = content)
    }
}

object MailTheme {
    val colors: MailColors
        @Composable @ReadOnlyComposable
        get() = LocalMailColors.current
}
