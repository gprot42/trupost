package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.material3.IconButton
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.designsystem.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.designsystem.theme.Tint

/** Screen title that scrolls with content (no app bar chrome). */
@Composable
fun LargeTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().padding(start = Space.gutter, end = if (trailing != null) Space.xs else Space.gutter, top = Space.l, bottom = Space.l)) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}

/** The gear that opens Settings; on every screen but Settings itself. Draws nothing when [onClick] is null. */
@Composable
fun SettingsButton(onClick: (() -> Unit)?) {
    if (onClick == null) return
    IconButton(onClick = onClick) {
        Icon(MailIcons.Settings, contentDescription = stringResource(R.string.settings_open))
    }
}

enum class NoticeTone { Info, Caution, Warning }

/** From this text size on, a notice's button sits under its text. */
private const val StackFontScale = 1.5f

/** Inline, dismissible-by-action message. Never a modal. */
@Composable
fun Notice(
    text: String,
    modifier: Modifier = Modifier,
    tone: NoticeTone = NoticeTone.Info,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    val (fg, bg, icon) = when (tone) {
        NoticeTone.Info -> Triple(MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer, MailIcons.ShieldCheck)
        NoticeTone.Caution -> Triple(MailTheme.colors.packages.content, MailTheme.colors.packages.container, MailIcons.Alert)
        NoticeTone.Warning -> Triple(MaterialTheme.colorScheme.onErrorContainer, MaterialTheme.colorScheme.errorContainer, MailIcons.Alert)
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
    ) {
        // With very large text there is no room for the button beside the words; it goes underneath instead of
        // squeezing the text into a column one word wide.
        val stacked = actionLabel != null && LocalDensity.current.fontScale >= StackFontScale
        Column(Modifier.padding(start = Space.l, end = Space.xs, top = Space.xs, bottom = Space.xs)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, Modifier.size(20.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Space.m).weight(1f))
                if (actionLabel != null && !stacked) {
                    TextButton(onClick = onAction) { Text(actionLabel, color = fg) }
                }
            }
            if (actionLabel != null && stacked) {
                TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) { Text(actionLabel, color = fg) }
            }
        }
    }
}

/**
 * Per-message privacy summary. Green when nothing could track you; neutral with an action when
 * remote content was blocked and can be loaded on request.
 */
@Composable
fun PrivacyShield(
    text: String,
    protectedState: Boolean,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    /** Opens the full privacy & security report. */
    onClick: (() -> Unit)? = null,
    clickLabel: String? = null,
) {
    val tint = if (protectedState) MailTheme.colors.protection else Tint(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
    Row(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(tint.container)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, onClick = onClick) else Modifier)
            .padding(start = Space.m, end = Space.xs)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (protectedState) MailIcons.ShieldCheck else MailIcons.Shield, null, Modifier.size(18.dp), tint = tint.content)
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = tint.content,
            modifier = Modifier.padding(start = Space.s, end = if (actionLabel == null) Space.s else 0.dp).weight(1f, fill = false),
        )
        if (actionLabel != null) {
            TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = Space.m)) {
                Text(actionLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

enum class TodayKind { Package, Travel, Bill }

data class TodayItem(val kind: TodayKind, val title: String, val detail: String, val key: String = "$kind|$title")

/**
 * Horizontal strip of glanceable cards at the top of the inbox, filled by the on-device Assistant.
 * Long-press (or the TalkBack action) explains why a card is there.
 */
@Composable
fun TodayStrip(
    items: List<TodayItem>,
    onClick: (TodayItem) -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: ((TodayItem) -> Unit)? = null,
    whyLabel: String = "Why is this here?",
) {
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        items(items, key = { it.key }) { item ->
            TodayCard(item, onClick = { onClick(item) }, onLongClick = onLongClick?.let { { it(item) } }, whyLabel = whyLabel)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TodayCard(
    item: TodayItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    whyLabel: String = "Why is this here?",
) {
    val colors = MailTheme.colors
    val (tint, icon) = when (item.kind) {
        TodayKind.Package -> colors.packages to MailIcons.Package
        TodayKind.Travel -> colors.travel to MailIcons.Plane
        TodayKind.Bill -> colors.bills to MailIcons.Receipt
    }
    Column(
        modifier
            .widthIn(min = 160.dp, max = 220.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(tint.container)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, role = Role.Button)
            .semantics {
                if (onLongClick != null) {
                    customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction(whyLabel) { onLongClick(); true })
                }
            }
            .padding(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint.content)
        Text(item.title, style = MaterialTheme.typography.titleSmall, color = tint.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.detail, style = MaterialTheme.typography.bodySmall, color = tint.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Bottom dock for one-handed use: account switcher, search and compose all within thumb reach.
 */
@Composable
fun BottomDock(
    searchLabel: String,
    composeLabel: String,
    accountLabel: String,
    accountInitial: String,
    onSearch: () -> Unit,
    onCompose: () -> Unit,
    onAccount: () -> Unit,
    modifier: Modifier = Modifier,
    accountNeedsAttention: Boolean = false,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        AccountButton(accountInitial, accountLabel, accountNeedsAttention, onAccount)
        Surface(
            onClick = onSearch,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
        ) {
            Row(Modifier.padding(horizontal = Space.l, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(MailIcons.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    searchLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Space.s),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Surface(
            onClick = onCompose,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = 2.dp,
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(MailIcons.Compose, composeLabel, Modifier.size(24.dp)) }
        }
    }
}

@Composable
fun AccountButton(initial: String, label: String, needsAttention: Boolean, onClick: () -> Unit) {
    Box {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(52.dp).semantics { contentDescription = label },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(initial, style = MaterialTheme.typography.titleMedium)
            }
        }
        if (needsAttention) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(14.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
                    .background(MaterialTheme.colorScheme.error, CircleShape),
            )
        }
    }
}

/** Circular initial badge used in account lists. */
@Composable
fun InitialBadge(initial: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primaryContainer) {
    Box(modifier.size(40.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
        Text(initial, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/** A tappable row in a settings-style list. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClick: () -> Unit = {},
) {
    val alpha = if (enabled) 1f else 0.55f
    Row(
        modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = Space.gutter, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(Modifier.padding(end = Space.l)) { leading() }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
            }
        }
        if (trailing != null) {
            Box(Modifier.padding(start = Space.m)) { trailing() }
        }
    }
}

/**
 * Attachment as a compact tile: icon, name, size. With [preview], a picture of the file sits above the name;
 * with [onPreview] (a file that could be previewed but isn't on the phone yet), a Preview button fetches it.
 */
@Composable
fun AttachmentTile(
    name: String,
    detail: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: ImageBitmap? = null,
    onPreview: (() -> Unit)? = null,
    loading: Boolean = false,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.widthIn(max = 260.dp),
    ) {
        Column(if (preview != null) Modifier.width(PREVIEW_WIDTH) else Modifier) {
            if (preview != null) {
                Image(
                    preview,
                    stringResource(R.string.attachment_preview_of, name),
                    Modifier.fillMaxWidth().height(PREVIEW_HEIGHT).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                )
            }
            Row(Modifier.padding(horizontal = Space.m, vertical = Space.s).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(MailIcons.Paperclip, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.padding(start = Space.s).weight(1f, fill = false)) {
                    Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    loading -> CircularProgressIndicator(Modifier.padding(start = Space.s).size(18.dp), strokeWidth = 2.dp)
                    onPreview != null && preview == null ->
                        TextButton(onClick = onPreview, Modifier.padding(start = Space.xs)) { Text(stringResource(R.string.attachment_preview)) }
                }
            }
        }
    }
}

private val PREVIEW_HEIGHT = 120.dp
private val PREVIEW_WIDTH = 200.dp

/** Centered illustration-free empty state: icon, title, body, optional action. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.xxl, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Box(
            Modifier.size(64.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) {
            Box(Modifier.padding(top = Space.s)) { action() }
        }
    }
}

/** Thin full-bleed divider aligned with list content. */
@Composable
fun ListDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(start = Space.gutter + Space.xs).height(1.dp).background(MailTheme.colors.divider))
}

/** Fixed-width spacer for the unread dot gutter, for content that should align with MessageRow text. */
val UnreadGutter = Space.s + Space.m + Space.xs
