package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space

/**
 * One conversation in a list. The sender name leads; unread state is shown three ways (dot, weight, accent date)
 * so it never relies on colour alone. With [MessageRow]'s `picture` on, a coloured circle with the sender's
 * initial comes first, which makes a long list quicker to scan.
 */
/** A tick when selected, the unread dot when unread, nothing otherwise. */
@Composable
private fun RowMarker(selected: Boolean, unread: Boolean) {
    if (selected) {
        Icon(MailIcons.Check, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
    } else if (unread) {
        Box(Modifier.size(8.dp).background(MailTheme.colors.unread, CircleShape))
    }
}

/**
 * The sender's "picture": their initial on a colour of their own. The colour is worked out from the name, so the
 * same sender always gets the same one; nothing is looked up, on the phone or anywhere else. Selected rows show a
 * tick there instead.
 */
@Composable
private fun SenderPicture(sender: String, selected: Boolean) {
    val dark = MaterialTheme.colorScheme.background.luminance() < Half
    val hue = (sender.lowercase().hashCode().mod(Hues) * (FullTurn / Hues)).toFloat()
    val fill = if (selected) MaterialTheme.colorScheme.primary else Color.hsl(hue, FillSaturation, if (dark) DarkFill else LightFill)
    val ink = if (selected) MaterialTheme.colorScheme.onPrimary else Color.hsl(hue, InkSaturation, if (dark) DarkInk else LightInk)
    Box(Modifier.size(PictureSize).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        if (selected) {
            Icon(MailIcons.Check, null, Modifier.size(20.dp), tint = ink)
        } else {
            Text(senderInitial(sender), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = ink)
        }
    }
}

@Composable
private fun SenderPictureSlot(shown: Boolean, sender: String, selected: Boolean) {
    if (!shown) return
    Box(Modifier.padding(start = Space.xs, end = Space.s, top = 2.dp)) { SenderPicture(sender, selected) }
}

/** The first letter or digit of the sender's name, in capitals; "?" when there is none. */
internal fun senderInitial(sender: String): String {
    val first = sender.firstOrNull { it.isLetterOrDigit() } ?: return "?"
    return first.uppercaseChar().toString()
}

private val PictureSize = 40.dp
private const val Hues = 12
private const val FullTurn = 360
private const val Half = 0.5f
private const val FillSaturation = 0.45f
private const val InkSaturation = 0.55f
private const val LightFill = 0.86f
private const val DarkFill = 0.30f
private const val LightInk = 0.28f
private const val DarkInk = 0.88f

@OptIn(ExperimentalFoundationApi::class) // combinedClickable, for long-press to select
@Composable
fun MessageRow(
    sender: String,
    subject: String,
    snippet: String,
    date: String,
    unread: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    messageCount: Int = 1,
    starred: Boolean = false,
    hasAttachments: Boolean = false,
    unreadLabel: String = "Unread",
    starredLabel: String = "Starred",
    attachmentLabel: String = "Has attachments",
    /** Long-press: start selecting. Also offered to TalkBack as [selectLabel]. */
    onLongClick: (() -> Unit)? = null,
    selectLabel: String? = null,
    /** In selection mode: highlighted, with a tick where the unread dot goes. */
    selected: Boolean = false,
    /** Compact density: no preview line and tighter spacing, so more rows fit. */
    compact: Boolean = false,
    /** The sender's initial on a coloured circle, before the text. */
    picture: Boolean = false,
) {
    val weight = if (unread) FontWeight.SemiBold else FontWeight.Normal
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = selectLabel)
            .semantics(mergeDescendants = true) {
                if (unread) stateDescription = unreadLabel
                if (onLongClick != null) this.selected = selected
            }
            .padding(start = Space.s, end = Space.gutter)
            .padding(vertical = if (compact) 8.dp else 14.dp),
    ) {
        Box(Modifier.width(Space.m).padding(top = 7.dp), contentAlignment = Alignment.TopCenter) {
            // With a picture, the tick for a selected row is on the picture.
            RowMarker(selected && !picture, unread)
        }
        SenderPictureSlot(picture, sender, selected)
        Column(Modifier.padding(start = Space.xs).weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        sender,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (messageCount > 1) {
                        Text(
                            "  $messageCount",
                            style = MaterialTheme.typography.labelMedium,
                            color = muted,
                        )
                    }
                }
                if (hasAttachments) {
                    Icon(MailIcons.Paperclip, attachmentLabel, Modifier.padding(start = Space.xs).size(16.dp), tint = muted)
                }
                if (starred) {
                    Icon(MailIcons.Star, starredLabel, Modifier.padding(start = Space.xs).size(16.dp), tint = MailTheme.colors.packages.content)
                }
                Text(
                    date,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                    color = if (unread) MaterialTheme.colorScheme.primary else muted,
                    modifier = Modifier.padding(start = Space.s),
                )
            }
            Text(
                subject,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = weight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact) {
                Text(
                    snippet,
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
