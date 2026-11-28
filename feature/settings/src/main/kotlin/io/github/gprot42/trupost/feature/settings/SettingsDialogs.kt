package io.github.gprot42.trupost.feature.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.data.AfterThreadAction
import io.github.gprot42.trupost.core.data.AttachmentDownload
import io.github.gprot42.trupost.core.data.ListDensity
import io.github.gprot42.trupost.core.data.MailSettings
import kotlin.math.abs
import io.github.gprot42.trupost.core.data.NotifyMode
import io.github.gprot42.trupost.core.data.RemoteImages
import io.github.gprot42.trupost.core.data.SwipeAction
import io.github.gprot42.trupost.core.data.ThemeMode
import io.github.gprot42.trupost.core.model.AccountId

/** Every choice dialog a settings row can open. */
internal enum class SettingsDialog {
    SWIPE_LEFT, SWIPE_RIGHT, NOTIFY, QUIET_START, QUIET_END, UNDO, DEFAULT_ACCOUNT, THEME, IMAGES, AFTER, KEEP, CHECK, DOWNLOAD,
    DENSITY, TEXT_SIZE, KEEP_FILES,
}

@Composable
internal fun SettingsDialogs(dialog: SettingsDialog?, state: SettingsUiState, viewModel: SettingsViewModel, onDismiss: () -> Unit) {
    val s = state.settings
    fun <T> pick(action: (T) -> Unit): (T) -> Unit = { action(it); onDismiss() }
    when (dialog) {
        null -> Unit
        SettingsDialog.SWIPE_LEFT, SettingsDialog.SWIPE_RIGHT -> {
            val left = dialog == SettingsDialog.SWIPE_LEFT
            ChoiceDialog(
                title = stringResource(if (left) R.string.settings_swipe_left else R.string.settings_swipe_right),
                options = SwipeAction.entries.map { it to stringResource(it.labelRes()) },
                selected = if (left) s.swipeLeft else s.swipeRight,
                onSelect = pick { a: SwipeAction -> if (left) viewModel.setSwipeLeft(a) else viewModel.setSwipeRight(a) },
                onDismiss = onDismiss,
            )
        }
        SettingsDialog.NOTIFY -> ChoiceDialog(
            title = stringResource(R.string.settings_notify_for),
            options = NotifyMode.entries.map { it to stringResource(it.labelRes()) },
            selected = s.notifyMode,
            onSelect = pick(viewModel::setNotifyMode),
            onDismiss = onDismiss,
        )
        SettingsDialog.QUIET_START, SettingsDialog.QUIET_END -> {
            val start = dialog == SettingsDialog.QUIET_START
            ChoiceDialog(
                title = stringResource(if (start) R.string.settings_quiet_from else R.string.settings_quiet_to),
                options = (0..23).map { it to hour(it) },
                selected = if (start) s.quietStart else s.quietEnd,
                onSelect = pick { h: Int -> if (start) viewModel.setQuiet(true, h, s.quietEnd) else viewModel.setQuiet(true, s.quietStart, h) },
                onDismiss = onDismiss,
            )
        }
        SettingsDialog.KEEP, SettingsDialog.CHECK, SettingsDialog.DOWNLOAD -> SyncDialogs(dialog, state.settings, viewModel, onDismiss)
        else -> PreferenceDialogs(dialog, state, viewModel, onDismiss)
    }
}

@Composable
private fun SyncDialogs(dialog: SettingsDialog, s: MailSettings, viewModel: SettingsViewModel, onDismiss: () -> Unit) {
    // Shrinking the window deletes mail from the phone, so it asks first.
    var shrinkTo by remember { mutableStateOf<Int?>(null) }
    when (dialog) {
        SettingsDialog.KEEP -> if (shrinkTo == null) {
            ChoiceDialog(
                title = stringResource(R.string.settings_keep_mail),
                options = MailSettings.SYNC_WINDOW_CHOICES.map { it to stringResource(windowLabelRes(it)) },
                selected = s.syncWindowDays,
                onSelect = { days ->
                    if (days < s.syncWindowDays) {
                        shrinkTo = days
                    } else {
                        viewModel.setWindowDays(days)
                        onDismiss()
                    }
                },
                onDismiss = onDismiss,
            )
        }
        SettingsDialog.CHECK -> ChoiceDialog(
            title = stringResource(R.string.settings_check_mail),
            options = MailSettings.BACKGROUND_SYNC_CHOICES.map { it to stringResource(checkLabelRes(it)) },
            selected = s.backgroundSyncMinutes,
            onSelect = { viewModel.setBackgroundSync(it); onDismiss() },
            onDismiss = onDismiss,
        )
        SettingsDialog.DOWNLOAD -> ChoiceDialog(
            title = stringResource(R.string.settings_download_attachments),
            options = AttachmentDownload.entries.map { it to stringResource(it.labelRes()) },
            selected = s.attachmentDownload,
            onSelect = { viewModel.setAttachmentDownload(it); onDismiss() },
            onDismiss = onDismiss,
        )
        else -> Unit
    }
    shrinkTo?.let { days ->
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.settings_keep_shorter_title, stringResource(windowLabelRes(days)))) },
            text = { Text(stringResource(R.string.settings_keep_shorter_body)) },
            confirmButton = {
                TextButton(onClick = { viewModel.setWindowDays(days); onDismiss() }) {
                    Text(stringResource(R.string.settings_keep_shorter_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
        )
    }
}

/** The account, appearance and reading choices; split out to keep each dialog switch readable. */
@Composable
private fun PreferenceDialogs(dialog: SettingsDialog, state: SettingsUiState, viewModel: SettingsViewModel, onDismiss: () -> Unit) {
    val s = state.settings
    fun <T> pick(action: (T) -> Unit): (T) -> Unit = { action(it); onDismiss() }
    when (dialog) {
        SettingsDialog.UNDO -> ChoiceDialog(
            title = stringResource(R.string.settings_undo_send),
            options = MailSettings.UNDO_SEND_CHOICES.map { it to pluralStringResource(R.plurals.settings_seconds, it, it) },
            selected = s.undoSendSeconds,
            onSelect = pick(viewModel::setUndoSend),
            onDismiss = onDismiss,
        )
        SettingsDialog.DEFAULT_ACCOUNT -> ChoiceDialog(
            title = stringResource(R.string.settings_default_account),
            options = state.accounts.map { it.id to it.email },
            selected = state.defaultAccount?.id,
            onSelect = pick { id: AccountId? -> id?.let(viewModel::setDefaultAccount) },
            onDismiss = onDismiss,
        )
        SettingsDialog.THEME -> ChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = ThemeMode.entries.map { it to stringResource(it.labelRes()) },
            selected = s.theme,
            onSelect = pick(viewModel::setTheme),
            onDismiss = onDismiss,
        )
        SettingsDialog.KEEP_FILES -> ChoiceDialog(
            title = stringResource(R.string.settings_keep_files),
            options = MailSettings.ATTACHMENT_KEEP_CHOICES.map { it to stringResource(keepFilesLabelRes(it)) },
            selected = s.attachmentKeepDays,
            onSelect = pick(viewModel::setAttachmentKeepDays),
            onDismiss = onDismiss,
        )
        SettingsDialog.TEXT_SIZE -> ChoiceDialog(
            title = stringResource(R.string.settings_text_size),
            options = MailSettings.TEXT_ZOOM_CHOICES.map { it to stringResource(R.string.settings_text_size_value, it) },
            selected = MailSettings.TEXT_ZOOM_CHOICES.minBy { abs(it - s.messageTextZoom) },
            onSelect = pick(viewModel::setMessageTextZoom),
            onDismiss = onDismiss,
        )
        SettingsDialog.IMAGES -> ChoiceDialog(
            title = stringResource(R.string.settings_remote_images),
            options = RemoteImages.entries.map { it to stringResource(it.labelRes()) + "\n" + stringResource(it.detailRes()) },
            selected = s.remoteImages,
            onSelect = pick(viewModel::setRemoteImages),
            onDismiss = onDismiss,
        )
        SettingsDialog.DENSITY -> ChoiceDialog(
            title = stringResource(R.string.settings_density),
            options = ListDensity.entries.map { it to stringResource(it.labelRes()) },
            selected = s.density,
            onSelect = pick(viewModel::setDensity),
            onDismiss = onDismiss,
        )
        SettingsDialog.AFTER -> ChoiceDialog(
            title = stringResource(R.string.settings_after_action),
            options = AfterThreadAction.entries.map { it to stringResource(it.labelRes()) },
            selected = s.afterThreadAction,
            onSelect = pick(viewModel::setAfterAction),
            onDismiss = onDismiss,
        )
        else -> Unit
    }
}
