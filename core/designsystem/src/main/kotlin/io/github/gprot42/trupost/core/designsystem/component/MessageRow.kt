package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Color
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
 * One conversation in a list. No avatar: the sender name leads, unread state is shown three ways
 * (dot, weight, accent date) so it never relies on colour alone.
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
            RowMarker(selected, unread)
        }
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
