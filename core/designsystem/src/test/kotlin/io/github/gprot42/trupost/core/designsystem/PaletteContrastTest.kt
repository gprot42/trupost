package io.github.gprot42.trupost.core.designsystem

import io.github.gprot42.trupost.core.designsystem.theme.Palette
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fails the build if a palette change breaks WCAG AA contrast. */
class PaletteContrastTest {

    private data class Pair(val name: String, val fg: Long, val bg: Long, val min: Double)

    private fun text(name: String, fg: Long, bg: Long) = Pair(name, fg, bg, 4.5)
    private fun ui(name: String, fg: Long, bg: Long) = Pair(name, fg, bg, 3.0)

    private fun check(theme: String, pairs: List<Pair>) = pairs.forEach { p ->
        val ratio = Palette.contrast(p.fg, p.bg)
        assertTrue("$theme ${p.name}: %.2f < ${p.min}".format(ratio), ratio >= p.min)
    }

    @Test
    fun lightThemeMeetsAA() = with(Palette.Light) {
        check(
            "light",
            listOf(
                text("ink/paper", ink, paper), text("ink/surface", ink, surface),
                text("muted/paper", inkMuted, paper), text("muted/surfaceVariant", inkMuted, surfaceVariant),
                text("accent/paper", accent, paper), text("onAccent/accent", onAccent, accent),
                text("onAccentContainer", onAccentContainer, accentContainer),
                text("onErrorContainer", onErrorContainer, errorContainer), text("error/paper", error, paper),
                text("amber", amber, amberContainer), text("indigo", indigo, indigoContainer),
                text("rose", rose, roseContainer), text("green", green, greenContainer),
                ui("outline/paper", outline, paper), ui("accent/surfaceVariant", accent, surfaceVariant), ui("unread dot", tick, paper),
                text("snackbar text", paper, ink), text("snackbar action", Palette.Dark.accent, ink),
            ),
        )
    }

    @Test
    fun darkThemeMeetsAA() = with(Palette.Dark) {
        check(
            "dark",
            listOf(
                text("ink/paper", ink, paper), text("ink/surface", ink, surface),
                text("muted/paper", inkMuted, paper), text("muted/surfaceVariant", inkMuted, surfaceVariant),
                text("accent/paper", accent, paper), text("onAccent/accent", onAccent, accent),
                text("onAccentContainer", onAccentContainer, accentContainer),
                text("onErrorContainer", onErrorContainer, errorContainer), text("error/surface", error, surface),
                text("amber", amber, amberContainer), text("indigo", indigo, indigoContainer),
                text("rose", rose, roseContainer), text("green", green, greenContainer),
                ui("outline/paper", outline, paper), ui("accent/surfaceVariant", accent, surfaceVariant), ui("unread dot", tick, paper),
                text("snackbar text", paper, ink), text("snackbar action", Palette.Light.accent, ink),
            ),
        )
    }

    @Test
    fun tokyoMidnightMeetsAA() = with(Palette.Tokyo) {
        check(
            "tokyo",
            listOf(
                text("ink/paper", ink, paper), text("ink/surface", ink, surface),
                text("muted/paper", inkMuted, paper), text("muted/surfaceVariant", inkMuted, surfaceVariant),
                text("accent/paper", accent, paper), text("onAccent/accent", onAccent, accent),
                text("onAccentContainer", onAccentContainer, accentContainer),
                text("onErrorContainer", onErrorContainer, errorContainer), text("error/surface", error, surface),
                text("amber", amber, amberContainer), text("indigo", indigo, indigoContainer),
                text("rose", rose, roseContainer), text("green", green, greenContainer),
                ui("outline/paper", outline, paper), ui("accent/surfaceVariant", accent, surfaceVariant), ui("unread dot", tick, paper),
                text("snackbar text", paper, ink), text("snackbar action", inverseAccent, ink),
            ),
        )
    }
}
