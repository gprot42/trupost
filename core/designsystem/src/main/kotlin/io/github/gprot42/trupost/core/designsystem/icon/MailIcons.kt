package io.github.gprot42.trupost.core.designsystem.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's own line icons (24dp grid, 1.75 stroke). Tinted by the Icon composable. */
object MailIcons {
    val Shield: ImageVector by lazy { stroke("Shield", "M12 2.8L19.5 5.6V11.2C19.5 15.9 16.3 19.8 12 21.2C7.7 19.8 4.5 15.9 4.5 11.2V5.6Z") }
    val ShieldCheck: ImageVector by lazy {
        stroke("ShieldCheck", "M12 2.8L19.5 5.6V11.2C19.5 15.9 16.3 19.8 12 21.2C7.7 19.8 4.5 15.9 4.5 11.2V5.6Z M8.8 11.8L11 14L15.4 9.6")
    }
    val Paperclip: ImageVector by lazy {
        stroke("Paperclip", "M15.5 7.5L8.6 14.4A2 2 0 0 0 11.4 17.2L18.6 10A4 4 0 0 0 12.9 4.3L5.7 11.5A6 6 0 0 0 14.2 20L20 14.2")
    }
    val Package: ImageVector by lazy {
        stroke("Package", "M3.5 7.2L12 2.9L20.5 7.2V16.8L12 21.1L3.5 16.8Z M3.5 7.2L12 11.5L20.5 7.2 M12 11.5V21.1 M7.8 5L16.2 9.3")
    }
    val Plane: ImageVector by lazy { stroke("Plane", "M3 11.2L21 3.5L14.2 21L11.3 13.1Z M11.3 13.1L21 3.5") }
    val Receipt: ImageVector by lazy {
        stroke("Receipt", "M6 2.8H18V21.2L15 19.4L12 21.2L9 19.4L6 21.2Z M9 7.8H15 M9 11.6H15 M9 15.4H12.5")
    }
    val Compose: ImageVector by lazy { stroke("Compose", "M4 20H8.2L19.1 9.1A2.1 2.1 0 0 0 16.1 6.1L5.2 17L4 20Z M14.6 7.6L17.6 10.6") }
    val Search: ImageVector by lazy { stroke("Search", "M10.8 17.6A6.8 6.8 0 1 0 10.8 4A6.8 6.8 0 1 0 10.8 17.6Z M15.8 15.8L20.5 20.5") }
    val Back: ImageVector by lazy { stroke("Back", "M15 5L8 12L15 19") }
    val Check: ImageVector by lazy { stroke("Check", "M5 12.5L9.5 17L19 7.5") }
    val Plus: ImageVector by lazy { stroke("Plus", "M12 5V19 M5 12H19") }
    val Inbox: ImageVector by lazy {
        stroke("Inbox", "M3.5 13.5L6 5.5H18L20.5 13.5V18.5H3.5Z M3.5 13.5H8.5L9.8 15.8H14.2L15.5 13.5H20.5")
    }
    val Star: ImageVector by lazy {
        fill("Star", "M12 3.2L14.6 8.6L20.5 9.4L16.2 13.5L17.3 19.4L12 16.6L6.7 19.4L7.8 13.5L3.5 9.4L9.4 8.6Z")
    }
    val Print: ImageVector by lazy { stroke("Print", "M7 8.5V3.5H17V8.5 M7 17H4.5V8.5H19.5V17H17 M7 14H17V20.5H7Z") }
    val Sparkle: ImageVector by lazy {
        stroke("Sparkle", "M10 4L11.8 9.2L17 11L11.8 12.8L10 18L8.2 12.8L3 11L8.2 9.2Z M18 3.5V7.5 M16 5.5H20 M18.5 16V19 M17 17.5H20")
    }
    val Globe: ImageVector by lazy {
        stroke("Globe", "M12 3.5A8.5 8.5 0 1 0 12 20.5A8.5 8.5 0 1 0 12 3.5Z M3.5 12H20.5 M12 3.5C8.8 6.8 8.8 17.2 12 20.5 M12 3.5C15.2 6.8 15.2 17.2 12 20.5")
    }

    /** Angle brackets: the message as it was sent, headers and all. */
    val Source: ImageVector by lazy { stroke("Source", "M8.5 7L3.5 12L8.5 17 M15.5 7L20.5 12L15.5 17") }

    val ChevronRight: ImageVector by lazy { stroke("ChevronRight", "M9.5 6L15.5 12L9.5 18") }
    val Sun: ImageVector by lazy {
        stroke("Sun", "M12 8A4 4 0 1 0 12 16A4 4 0 1 0 12 8Z M12 3V5 M12 19V21 M3 12H5 M19 12H21 M5.6 5.6L7 7 M17 17L18.4 18.4 M5.6 18.4L7 17 M17 7L18.4 5.6")
    }
    val Sync: ImageVector by lazy { stroke("Sync", "M19.5 9A8 8 0 0 0 5 8.5 M4.5 4.5V8.5H8.5 M4.5 15A8 8 0 0 0 19 15.5 M19.5 19.5V15.5H15.5") }
    val Info: ImageVector by lazy { stroke("Info", "M12 3.5A8.5 8.5 0 1 0 12 20.5A8.5 8.5 0 1 0 12 3.5Z M12 11V16.5 M12 7.5V8") }
    val Lock: ImageVector by lazy { stroke("Lock", "M6 10.5H18V20H6Z M8.5 10.5V7.5A3.5 3.5 0 0 1 15.5 7.5V10.5") }
    val Picture: ImageVector by lazy {
        stroke("Picture", "M3.5 5H20.5V19H3.5Z M3.5 16L8.5 11L12.5 15L15 12.5L20.5 18 M15.5 9A1.5 1.5 0 1 0 15.5 9.01")
    }
    val Folder: ImageVector by lazy { stroke("Folder", "M3.5 6.5V18.5H20.5V8.5H11.5L9.5 6.5Z") }
    val Label: ImageVector by lazy { stroke("Label", "M3.5 6.5H15.5L20.5 12L15.5 17.5H3.5Z") }
    val Spam: ImageVector by lazy { stroke("Spam", "M8.2 3.5H15.8L20.5 8.2V15.8L15.8 20.5H8.2L3.5 15.8V8.2Z M12 7.5V13 M12 16V16.5") }
    val Draft: ImageVector by lazy { stroke("Draft", "M6 3.5H14L18 7.5V20.5H6Z M14 3.5V7.5H18 M9 12H15 M9 15.5H13") }
    val Archive: ImageVector by lazy { stroke("Archive", "M3.5 5H20.5V8.8H3.5Z M5 8.8V18.5H19V8.8 M12 11.2V15.8 M9.8 13.6L12 15.8L14.2 13.6") }
    val Trash: ImageVector by lazy { stroke("Trash", "M4 6.5H20 M9 6.5V4.5H15V6.5 M6 6.5L7 20H17L18 6.5 M10 10.5V16 M14 10.5V16") }
    val Reply: ImageVector by lazy { stroke("Reply", "M9.5 6L4 11.5L9.5 17 M4 11.5H14A6 6 0 0 1 20 17.5V19") }
    val ReplyAll: ImageVector by lazy { stroke("ReplyAll", "M8 6L2.5 11.5L8 17 M12.5 6L7 11.5L12.5 17 M7 11.5H15A6 6 0 0 1 21 17.5V19") }
    val Forward: ImageVector by lazy { stroke("Forward", "M14.5 6L20 11.5L14.5 17 M20 11.5H10A6 6 0 0 0 4 17.5V19") }
    val Envelope: ImageVector by lazy { stroke("Envelope", "M3.5 6H20.5V18H3.5Z M3.5 6.5L12 13L20.5 6.5") }
    val EnvelopeOpen: ImageVector by lazy { stroke("EnvelopeOpen", "M3.5 10L12 4.5L20.5 10V19H3.5Z M3.5 10L12 15.5L20.5 10") }
    val Send: ImageVector by lazy { stroke("Send", "M12 19.5V5 M6 11L12 5L18 11") }
    val Close: ImageVector by lazy { stroke("Close", "M6 6L18 18 M18 6L6 18") }
    /** A gear: reads as "settings" everywhere, never as "filter". */
    val Settings: ImageVector by lazy {
        stroke("Settings", "M18.59 9.96 L20.87 10.48 L20.87 13.52 L18.59 14.04 L18.10 15.22 L19.35 17.20 L17.20 19.35 L15.22 18.10 L14.04 18.59 L13.52 20.87 L10.48 20.87 L9.96 18.59 L8.78 18.10 L6.80 19.35 L4.65 17.20 L5.90 15.22 L5.41 14.04 L3.13 13.52 L3.13 10.48 L5.41 9.96 L5.90 8.78 L4.65 6.80 L6.80 4.65 L8.78 5.90 L9.96 5.41 L10.48 3.13 L13.52 3.13 L14.04 5.41 L15.22 5.90 L17.20 4.65 L19.35 6.80 L18.10 8.78Z M12 9A3 3 0 1 0 12 15A3 3 0 1 0 12 9Z")
    }
    val StarOutline: ImageVector by lazy {
        stroke("StarOutline", "M12 3.2L14.6 8.6L20.5 9.4L16.2 13.5L17.3 19.4L12 16.6L6.7 19.4L7.8 13.5L3.5 9.4L9.4 8.6Z")
    }
    val Clock: ImageVector by lazy { stroke("Clock", "M12 3.5A8.5 8.5 0 1 0 12 20.5A8.5 8.5 0 1 0 12 3.5Z M12 7.5V12L15 14") }
    val More: ImageVector by lazy {
        fill("More", "M12 4.5A1.6 1.6 0 1 0 12 7.7A1.6 1.6 0 1 0 12 4.5Z M12 10.4A1.6 1.6 0 1 0 12 13.6A1.6 1.6 0 1 0 12 10.4Z M12 16.3A1.6 1.6 0 1 0 12 19.5A1.6 1.6 0 1 0 12 16.3Z")
    }
    val Bell: ImageVector by lazy { stroke("Bell", "M6 16.5H18L16.5 14.5V10.5A4.5 4.5 0 0 0 7.5 10.5V14.5Z M10.5 19.5A1.5 1.5 0 0 0 13.5 19.5") }
    val BellOff: ImageVector by lazy { stroke("BellOff", "M6 16.5H16.5 M7.5 10.5V14.5L6 16.5 M9.6 6.6A4.5 4.5 0 0 1 16.5 10.5V13.5 M10.5 19.5A1.5 1.5 0 0 0 13.5 19.5 M4 4L20 20") }
    val Block: ImageVector by lazy { stroke("Block", "M12 3.5A8.5 8.5 0 1 0 12 20.5A8.5 8.5 0 1 0 12 3.5Z M6 6L18 18") }
    val Screener: ImageVector by lazy { stroke("Screener", "M4 5H20L14 12.5V19L10 17V12.5Z") }
    val Person: ImageVector by lazy { stroke("Person", "M12 4A3.6 3.6 0 1 0 12 11.2A3.6 3.6 0 1 0 12 4Z M5 20A7 7 0 0 1 19 20") }
    val Alert: ImageVector by lazy { stroke("Alert", "M12 3.5L21 19.5H3Z M12 9.5V13.8 M12 16.6V16.8") }

    private fun stroke(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = addPathNodes(path),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.75f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()

    private fun fill(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
        .build()
}
