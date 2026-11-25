package com.example.mail.feature.settings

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
import com.example.mail.core.data.AfterThreadAction
import com.example.mail.core.data.AttachmentDownload
import com.example.mail.core.data.NotifyMode
import com.example.mail.core.data.RemoteImages
import com.example.mail.core.data.SwipeAction
import com.example.mail.core.data.ThemeMode
import com.example.mail.core.designsystem.component.ListRow
import com.example.mail.core.designsystem.theme.Space
import com.example.mail.core.model.Provider

@Composable
internal fun Section(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xl, bottom = Space.xs),
    )
}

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
            Column {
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

@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(
        title = title,
        subtitle = subtitle,
        trailing = { Switch(checked = checked, onCheckedChange = null) },
        onClick = { onChange(!checked) },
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
    Provider.DEMO -> R.string.settings_provider_demo
}
