package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Tint
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.github.gprot42.trupost.core.data.AfterThreadAction
import io.github.gprot42.trupost.core.data.AttachmentDownload
import io.github.gprot42.trupost.core.data.ListDensity
import io.github.gprot42.trupost.core.data.NotifyMode
import io.github.gprot42.trupost.core.data.RemoteImages
import io.github.gprot42.trupost.core.data.SwipeAction
import io.github.gprot42.trupost.core.data.ThemeMode
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Provider

/** Collects the rows of a [SettingsGroup], so the group can draw dividers between them. */
internal class GroupScope {
    val rows = mutableListOf<@Composable () -> Unit>()

    fun row(content: @Composable () -> Unit) {
        rows += content
    }
}

/**
 * A titled card of related settings. Rows sit on one rounded surface with hairlines between them, so a page reads
 * as a few groups instead of one long list.
 */
@Composable
internal fun SettingsGroup(title: String? = null, footer: String? = null, build: GroupScope.() -> Unit) {
    val rows = GroupScope().apply(build).rows
    if (rows.isEmpty()) return
    Column(Modifier.padding(horizontal = Space.l).padding(top = Space.l)) {
        if (title != null) GroupLabel(title)
        Column(Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
            rows.forEachIndexed { i, row ->
                if (i > 0) HorizontalDivider(Modifier.padding(start = Space.l), color = MailTheme.colors.divider)
                row()
            }
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Space.m, end = Space.m, top = Space.s),
            )
        }
    }
}

/** The small coloured heading above a group. */
@Composable
internal fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = Space.m, bottom = Space.s).semantics { heading() },
    )
}

/** A line of explanation between or after groups. */
@Composable
internal fun GroupNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Space.l + Space.m).padding(top = Space.l),
    )
}

/**
 * One setting. [icon] gets a tinted tile (used on the home screen and for the main rows of a page);
 * [chevron] marks rows that open another screen.
 */
@Composable
internal fun SettingRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    tint: Tint? = null,
    chevron: Boolean = false,
    enabled: Boolean = true,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    /** Something other than an icon tile at the start, such as an account's initial. */
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = Space.l, vertical = Space.m)
            .alpha(if (enabled) 1f else DisabledAlpha),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            val colors = tint ?: Tint(MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
            Box(Modifier.size(36.dp).clip(TileShape).background(colors.container), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = colors.content)
            }
            Spacer(Modifier.width(Space.l))
        } else if (leading != null) {
            leading()
            Spacer(Modifier.width(Space.l))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(Space.m))
            trailing()
        }
        if (chevron) {
            Icon(MailIcons.ChevronRight, null, Modifier.padding(start = Space.s).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A row whose whole width toggles the switch. */
@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        trailing = { Switch(checked = checked, onCheckedChange = null) },
        onClick = { onChange(!checked) },
    )
}

/** A removable entry in a list of people (VIPs, blocked senders, trusted image senders). */
@Composable
internal fun PersonRow(address: String, actionLabel: String, subtitle: String? = null, onAction: () -> Unit) {
    SettingRow(title = address, subtitle = subtitle, trailing = { TextButton(onClick = onAction) { Text(actionLabel) } })
}

@Composable
internal fun SearchField(query: String, onQuery: (String) -> Unit, hint: String, clearLabel: String, modifier: Modifier = Modifier) {
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(hint) },
        leadingIcon = { Icon(MailIcons.Search, null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQuery("") }) { Icon(MailIcons.Close, clearLabel) } }
        } else {
            null
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.l),
    )
}

private val CardShape = RoundedCornerShape(20.dp)
private val TileShape = RoundedCornerShape(10.dp)
private const val DisabledAlpha = 0.55f

@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // A long list (the translation languages) scrolls inside the dialog.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value) })
                            .padding(vertical = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Text(label, Modifier.padding(start = Space.m), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_done)) } },
    )
}

internal fun hour(h: Int): String = java.time.LocalTime.of(h, 0)
    .format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))

internal fun NotifyMode.labelRes() = when (this) {
    NotifyMode.ALL -> R.string.settings_notify_all
    NotifyMode.VIP_ONLY -> R.string.settings_notify_vip
    NotifyMode.OFF -> R.string.settings_notify_off
}

internal fun SwipeAction.labelRes() = when (this) {
    SwipeAction.ARCHIVE -> R.string.settings_action_archive
    SwipeAction.DELETE -> R.string.settings_action_delete
    SwipeAction.READ_TOGGLE -> R.string.settings_action_read
    SwipeAction.SNOOZE -> R.string.settings_action_snooze
    SwipeAction.NONE -> R.string.settings_action_none
}

internal fun ThemeMode.labelRes() = when (this) {
    ThemeMode.SYSTEM -> R.string.settings_theme_system
    ThemeMode.LIGHT -> R.string.settings_theme_light
    ThemeMode.DARK -> R.string.settings_theme_dark
    ThemeMode.TOKYO_MIDNIGHT -> R.string.settings_theme_tokyo
}

internal fun RemoteImages.labelRes() = when (this) {
    RemoteImages.ASK -> R.string.settings_images_ask
    RemoteImages.ALWAYS -> R.string.settings_images_always
}

internal fun RemoteImages.detailRes() = when (this) {
    RemoteImages.ASK -> R.string.settings_images_ask_detail
    RemoteImages.ALWAYS -> R.string.settings_images_always_detail
}

internal fun AfterThreadAction.labelRes() = when (this) {
    AfterThreadAction.LIST -> R.string.settings_after_list
    AfterThreadAction.NEWER -> R.string.settings_after_newer
    AfterThreadAction.OLDER -> R.string.settings_after_older
}

internal fun ListDensity.labelRes() = when (this) {
    ListDensity.COMFORTABLE -> R.string.settings_density_comfortable
    ListDensity.COMPACT -> R.string.settings_density_compact
}

internal fun AttachmentDownload.labelRes() = when (this) {
    AttachmentDownload.ON_TAP -> R.string.settings_download_tap
    AttachmentDownload.WIFI -> R.string.settings_download_wifi
    AttachmentDownload.ALWAYS -> R.string.settings_download_always
}

internal fun windowLabelRes(days: Int) = when (days) {
    90 -> R.string.settings_days_90
    365 -> R.string.settings_days_365
    else -> R.string.settings_days_30
}

internal fun keepFilesLabelRes(days: Int) = when (days) {
    30 -> R.string.settings_keep_files_30
    90 -> R.string.settings_keep_files_90
    365 -> R.string.settings_keep_files_365
    else -> R.string.settings_keep_files_always
}

internal fun checkLabelRes(minutes: Int) = when (minutes) {
    15 -> R.string.settings_check_15
    30 -> R.string.settings_check_30
    60 -> R.string.settings_check_60
    else -> R.string.settings_check_open
}

internal fun Provider.labelRes() = when (this) {
    Provider.GMAIL -> R.string.settings_provider_gmail
    Provider.MICROSOFT -> R.string.settings_provider_microsoft
    Provider.IMAP -> R.string.settings_provider_imap
    Provider.POP3 -> R.string.settings_provider_pop3
    Provider.JMAP -> R.string.settings_provider_jmap
    Provider.EXCHANGE -> R.string.settings_provider_exchange
    Provider.DEMO -> R.string.settings_provider_demo
}
