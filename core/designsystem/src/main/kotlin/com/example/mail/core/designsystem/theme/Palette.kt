package com.example.mail.core.designsystem.theme

/**
 * Raw colour tokens as ARGB longs, kept free of Compose so contrast can be unit-tested on the JVM.
 *
 * Identity: warm "paper" neutrals, near-black "ink", and one accent ("lagoon" teal) used sparingly
 * for unread state and primary actions. Category tints are only for small chips and cards.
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
        const val lagoon = 0xFF0B6E66
        const val onLagoon = 0xFFFFFFFF
        const val lagoonContainer = 0xFFCDEDE8
        const val onLagoonContainer = 0xFF00322E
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
        const val lagoon = 0xFF6FD3C7
        const val onLagoon = 0xFF00332E
        const val lagoonContainer = 0xFF0F4F49
        const val onLagoonContainer = 0xFFC8F1EC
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
