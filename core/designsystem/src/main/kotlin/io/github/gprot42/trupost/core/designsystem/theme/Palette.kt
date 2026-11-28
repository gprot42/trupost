package io.github.gprot42.trupost.core.designsystem.theme

/**
 * Raw colour tokens as ARGB longs, kept free of Compose so contrast can be unit-tested on the JVM.
 *
 * Identity, from the Trupost icon: warm "paper" neutrals, near-black "ink", the icon's night indigo as the accent
 * for primary actions and selection, and the green of its tick for unread mail. On dark backgrounds the roles
 * follow the icon too: the tick's mint is the accent, on night indigo containers.
 * Category tints are only for small chips and cards.
 * Every text pairing meets WCAG AA (4.5:1) — enforced by PaletteContrastTest.
 */
object Palette {
    object Light {
        const val paper = 0xFFFAF8F5
        const val surface = 0xFFFFFFFF
        const val surfaceVariant = 0xFFF1EEE9
        const val ink = 0xFF1D1B19
        const val inkMuted = 0xFF5E5A55
        const val outline = 0xFF8C867F
        const val divider = 0xFFE6E1DA
        const val accent = 0xFF2B3078
        const val onAccent = 0xFFFFFFFF
        const val accentContainer = 0xFFE0E3FA
        const val onAccentContainer = 0xFF14173F

        /** The icon's tick, darkened until it shows on paper: the unread dot. */
        const val tick = 0xFF0B7F50
        const val error = 0xFFB3261E
        const val errorContainer = 0xFFFBE3E0
        const val onErrorContainer = 0xFF5C1210

        const val amber = 0xFF8A5300
        const val amberContainer = 0xFFFCEBD2
        const val indigo = 0xFF3E4BA8
        const val indigoContainer = 0xFFE2E5FA
        const val rose = 0xFFA3324F
        const val roseContainer = 0xFFFADDE4
        const val green = 0xFF2E6B3A
        const val greenContainer = 0xFFDDF0DF
    }

    object Dark {
        const val paper = 0xFF121315
        const val surface = 0xFF1A1C1E
        const val surfaceVariant = 0xFF24272A
        const val ink = 0xFFECE8E3
        const val inkMuted = 0xFFABA59E
        const val outline = 0xFF8F8981
        const val divider = 0xFF2E3135
        const val accent = 0xFF3DDC97
        const val onAccent = 0xFF00311C
        const val accentContainer = 0xFF2B3078
        const val onAccentContainer = 0xFFDDE0FF
        const val tick = 0xFF3DDC97
        const val error = 0xFFFFB4AB
        const val errorContainer = 0xFF5C1A16
        const val onErrorContainer = 0xFFFFDAD5

        const val amber = 0xFFF2B866
        const val amberContainer = 0xFF3D2A0D
        const val indigo = 0xFFB7C0FF
        const val indigoContainer = 0xFF252B55
        const val rose = 0xFFF5A9BC
        const val roseContainer = 0xFF4A1C29
        const val green = 0xFF9AD7A4
        const val greenContainer = 0xFF18361E
    }

    /**
     * "Tokyo Midnight": deep navy with soft blue-white text and a periwinkle accent, in the spirit of the
     * Tokyo Night editor palette. Easier on the eyes at night than neutral grey-black.
     */
    object Tokyo {
        const val paper = 0xFF1A1B26
        const val surface = 0xFF1F2335
        const val surfaceVariant = 0xFF292E42
        const val ink = 0xFFC0CAF5
        const val inkMuted = 0xFFA9B1D6
        const val outline = 0xFF737AA2
        const val divider = 0xFF2F3549
        const val accent = 0xFF7AA2F7
        const val onAccent = 0xFF10172E
        const val accentContainer = 0xFF2E3C64
        const val onAccentContainer = 0xFFD5E0FF
        const val tick = 0xFF7AA2F7
        const val error = 0xFFF7768E
        const val errorContainer = 0xFF4A1F2C
        const val onErrorContainer = 0xFFFFD9DF

        /** The accent on a light (inverse) surface such as a snackbar. */
        const val inverseAccent = 0xFF24409A

        const val amber = 0xFFE0AF68
        const val amberContainer = 0xFF3A2F1B
        const val indigo = 0xFFBB9AF7
        const val indigoContainer = 0xFF34284F
        const val rose = 0xFFFF9E64
        const val roseContainer = 0xFF45291A
        const val green = 0xFF9ECE6A
        const val greenContainer = 0xFF263A1E
    }

    /** WCAG 2.x contrast ratio between two opaque ARGB colours. */
    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
