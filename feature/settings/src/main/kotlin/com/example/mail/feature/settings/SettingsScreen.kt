package com.example.mail.feature.settings

import com.example.mail.core.designsystem.theme.Space
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.AlertDialog
import android.provider.Settings
import android.net.Uri
import android.content.Intent
import com.example.mail.core.data.SyncSettings
import com.example.mail.core.data.AttachmentDownload
import com.example.mail.core.data.AppInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.mail.core.data.AccountRepository
import com.example.mail.core.data.MailRules
import com.example.mail.core.data.MailSettings
import com.example.mail.core.data.NotifyMode
import com.example.mail.core.data.ThemeMode
import com.example.mail.core.data.RemoteImages
import com.example.mail.core.data.AfterThreadAction
import com.example.mail.core.data.SenderPrefs
import androidx.compose.ui.platform.LocalContext
import com.example.mail.core.security.DeviceAuth
import com.example.mail.core.data.SettingsRepository
import com.example.mail.core.data.SwipeAction
import com.example.mail.core.designsystem.component.LargeTitle
import com.example.mail.core.designsystem.component.ListRow
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.MailTheme
import com.example.mail.core.model.Account
import com.example.mail.core.model.AccountId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val settings: MailSettings = MailSettings(),
    val accounts: List<Account> = emptyList(),
    val blocked: List<SenderPrefs> = emptyList(),
    val vips: List<SenderPrefs> = emptyList(),
) {
    /** The account new mail is written from: the chosen one if it still exists, else the first. */
    val defaultAccount: Account? get() = accounts.firstOrNull { it.id.value == settings.defaultAccountId } ?: accounts.firstOrNull()
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    accounts: AccountRepository,
    private val rules: MailRules,
    private val sync: SyncSettings,
    val appInfo: AppInfo,
) : ViewModel() {
    val state = combine(repo.settings, accounts.accounts, rules.observeBlocked(), rules.observeVips(), ::SettingsUiState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setNotifyMode(m: NotifyMode) = viewModelScope.launch { repo.setNotifyMode(m) }
    fun setQuiet(enabled: Boolean, start: Int, end: Int) = viewModelScope.launch { repo.setQuietHours(enabled, start, end) }
    fun setAppLock(on: Boolean) = viewModelScope.launch { repo.setAppLock(on) }
    fun setSmartReplies(on: Boolean) = viewModelScope.launch { repo.setSmartReplies(on) }
    fun setScreener(on: Boolean) = viewModelScope.launch { if (on) rules.enableScreener() else rules.disableScreener() }
    fun unblock(address: String) = viewModelScope.launch { rules.unblock(address) }
    fun removeVip(address: String) = viewModelScope.launch { rules.setVip(address, false) }

    fun setSwipeLeft(a: SwipeAction) = viewModelScope.launch { repo.setSwipeLeft(a) }
    fun setSwipeRight(a: SwipeAction) = viewModelScope.launch { repo.setSwipeRight(a) }
    fun setUndoSend(s: Int) = viewModelScope.launch { repo.setUndoSendSeconds(s) }
    fun setDefaultAccount(id: AccountId) = viewModelScope.launch { repo.setDefaultAccount(id) }
    fun setTheme(t: ThemeMode) = viewModelScope.launch { repo.setTheme(t) }
    fun setRemoteImages(r: RemoteImages) = viewModelScope.launch { repo.setRemoteImages(r) }
    fun forgetImageSender(address: String) = viewModelScope.launch { repo.setImagesFromSender(address, false) }
    fun setConfirmDelete(on: Boolean) = viewModelScope.launch { repo.setConfirmDelete(on) }
    fun setAfterAction(a: AfterThreadAction) = viewModelScope.launch { repo.setAfterThreadAction(a) }
    fun setWindowDays(days: Int) = viewModelScope.launch { sync.setWindowDays(days) }
    fun setBackgroundSync(minutes: Int) = viewModelScope.launch { sync.setBackgroundSyncMinutes(minutes) }
    fun setAttachmentDownload(mode: AttachmentDownload) = viewModelScope.launch { repo.setAttachmentDownload(mode) }
}

private enum class SettingsDialog {
    SWIPE_LEFT, SWIPE_RIGHT, NOTIFY, QUIET_START, QUIET_END, UNDO, DEFAULT_ACCOUNT, THEME, IMAGES, AFTER, KEEP, CHECK, DOWNLOAD,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsRoute(
    onBack: () -> Unit,
    onOpenAccount: (AccountId) -> Unit = {},
    onAddAccount: () -> Unit = {},
    onOpenLicences: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<SettingsDialog?>(null) }

    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.settings_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            LargeTitle(stringResource(R.string.settings_title))
            AccountsSection(state, onOpenAccount, onAddAccount, onPickDefault = { dialog = SettingsDialog.DEFAULT_ACCOUNT })
            GeneralSections(state, viewModel, onDialog = { dialog = it })
            SyncSection(state.settings, onDialog = { dialog = it })
            PeopleSections(state, viewModel)
            AboutSection(viewModel.appInfo, onOpenLicences)
        }
    }

    SettingsDialogs(dialog, state, viewModel, onDismiss = { dialog = null })
}

@Composable
private fun AccountsSection(state: SettingsUiState, onOpenAccount: (AccountId) -> Unit, onAddAccount: () -> Unit, onPickDefault: () -> Unit) {
    Section(stringResource(R.string.settings_accounts))
    state.accounts.forEach { account ->
        ListRow(
            title = account.email,
            subtitle = if (account.needsReauth) stringResource(R.string.settings_account_needs_sign_in) else stringResource(account.provider.labelRes()),
            leading = { Icon(MailIcons.Person, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = { onOpenAccount(account.id) },
        )
    }
    ListRow(
        title = stringResource(R.string.settings_add_account),
        leading = { Icon(MailIcons.Plus, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        onClick = onAddAccount,
    )
    if (state.accounts.size > 1) {
        ListRow(title = stringResource(R.string.settings_default_account), subtitle = state.defaultAccount?.email, onClick = onPickDefault)
    }
}

@Composable
private fun GeneralSections(state: SettingsUiState, viewModel: SettingsViewModel, onDialog: (SettingsDialog) -> Unit) {
    val s = state.settings
    Section(stringResource(R.string.settings_appearance))
    ListRow(title = stringResource(R.string.settings_theme), subtitle = stringResource(s.theme.labelRes()), onClick = { onDialog(SettingsDialog.THEME) })

    Section(stringResource(R.string.settings_reading))
    ListRow(
        title = stringResource(R.string.settings_remote_images),
        subtitle = stringResource(s.remoteImages.labelRes()) + ". " + stringResource(s.remoteImages.detailRes()),
        onClick = { onDialog(SettingsDialog.IMAGES) },
    )
    ListRow(
        title = stringResource(R.string.settings_after_action),
        subtitle = stringResource(s.afterThreadAction.labelRes()),
        onClick = { onDialog(SettingsDialog.AFTER) },
    )
    SwitchRow(
        title = stringResource(R.string.settings_confirm_delete),
        subtitle = stringResource(R.string.settings_confirm_delete_detail),
        checked = s.confirmDelete,
        onChange = viewModel::setConfirmDelete,
    )

    Section(stringResource(R.string.settings_swipe))
    ListRow(
        title = stringResource(R.string.settings_swipe_left),
        subtitle = stringResource(s.swipeLeft.labelRes()),
        onClick = { onDialog(SettingsDialog.SWIPE_LEFT) },
    )
    ListRow(
        title = stringResource(R.string.settings_swipe_right),
        subtitle = stringResource(s.swipeRight.labelRes()),
        onClick = { onDialog(SettingsDialog.SWIPE_RIGHT) },
    )

    Section(stringResource(R.string.settings_notifications))
    ListRow(
        title = stringResource(R.string.settings_notify_for),
        subtitle = stringResource(s.notifyMode.labelRes()) +
            if (state.accounts.size > 1) ". " + stringResource(R.string.settings_notify_all_accounts_hint) else "",
        onClick = { onDialog(SettingsDialog.NOTIFY) },
    )
    SwitchRow(
        title = stringResource(R.string.settings_quiet_hours),
        subtitle = stringResource(R.string.settings_quiet_hours_detail, hour(s.quietStart), hour(s.quietEnd)),
        checked = s.quietHoursEnabled,
        onChange = { viewModel.setQuiet(it, s.quietStart, s.quietEnd) },
    )
    if (s.quietHoursEnabled) {
        ListRow(title = stringResource(R.string.settings_quiet_from), subtitle = hour(s.quietStart), onClick = { onDialog(SettingsDialog.QUIET_START) })
        ListRow(title = stringResource(R.string.settings_quiet_to), subtitle = hour(s.quietEnd), onClick = { onDialog(SettingsDialog.QUIET_END) })
    }
    val context = LocalContext.current
    ListRow(
        title = stringResource(R.string.settings_sound_all),
        subtitle = stringResource(R.string.settings_sound_all_detail),
        onClick = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        },
    )

    Section(stringResource(R.string.settings_security))
    val canLock = remember { DeviceAuth.available(context) }
    SwitchRow(
        title = stringResource(R.string.settings_app_lock),
        subtitle = stringResource(if (canLock) R.string.settings_app_lock_detail else R.string.settings_app_lock_unavailable),
        checked = s.appLockEnabled && canLock,
        onChange = { if (canLock) viewModel.setAppLock(it) },
    )

    Section(stringResource(R.string.settings_screener))
    SwitchRow(
        title = stringResource(R.string.settings_screener_toggle),
        subtitle = stringResource(R.string.settings_screener_detail),
        checked = s.screenerEnabled,
        onChange = viewModel::setScreener,
    )

    Section(stringResource(R.string.settings_sending))
    SwitchRow(
        title = stringResource(R.string.settings_smart_replies),
        subtitle = stringResource(R.string.settings_smart_replies_detail),
        checked = s.smartReplies,
        onChange = viewModel::setSmartReplies,
    )
    ListRow(
        title = stringResource(R.string.settings_undo_send),
        subtitle = pluralStringResource(R.plurals.settings_seconds, s.undoSendSeconds, s.undoSendSeconds),
        onClick = { onDialog(SettingsDialog.UNDO) },
    )
}

@Composable
private fun SyncSection(s: MailSettings, onDialog: (SettingsDialog) -> Unit) {
    Section(stringResource(R.string.settings_sync))
    ListRow(
        title = stringResource(R.string.settings_keep_mail),
        subtitle = stringResource(R.string.settings_keep_mail_detail, stringResource(windowLabelRes(s.syncWindowDays))),
        onClick = { onDialog(SettingsDialog.KEEP) },
    )
    ListRow(
        title = stringResource(R.string.settings_check_mail),
        subtitle = stringResource(checkLabelRes(s.backgroundSyncMinutes)) + ". " +
            stringResource(if (s.backgroundSyncMinutes > 0) R.string.settings_check_detail else R.string.settings_check_open_detail),
        onClick = { onDialog(SettingsDialog.CHECK) },
    )
    ListRow(
        title = stringResource(R.string.settings_download_attachments),
        subtitle = stringResource(s.attachmentDownload.labelRes()) +
            if (s.attachmentDownload != AttachmentDownload.ON_TAP) ". " + stringResource(R.string.settings_download_detail) else "",
        onClick = { onDialog(SettingsDialog.DOWNLOAD) },
    )
}

@Composable
private fun AboutSection(info: AppInfo, onOpenLicences: () -> Unit) {
    val context = LocalContext.current
    Section(stringResource(R.string.settings_about))
    Text(
        stringResource(R.string.settings_about_detail),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.xs),
    )
    ListRow(title = stringResource(R.string.settings_version), subtitle = stringResource(R.string.settings_version_value, info.versionName, info.versionCode))
    if (info.privacyPolicyUrl.isNotBlank()) {
        ListRow(
            title = stringResource(R.string.settings_privacy_policy),
            subtitle = info.privacyPolicyUrl,
            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.privacyPolicyUrl))) } },
        )
    }
    ListRow(title = stringResource(R.string.settings_licences), subtitle = stringResource(R.string.settings_licences_detail), onClick = onOpenLicences)
    Spacer(Modifier.height(Space.xl))
}

@Composable
private fun PeopleSections(state: SettingsUiState, viewModel: SettingsViewModel) {
    if (state.vips.isNotEmpty()) {
        Section(stringResource(R.string.settings_vips))
        state.vips.forEach { v ->
            ListRow(title = v.address, trailing = { TextButton(onClick = { viewModel.removeVip(v.address) }) { Text(stringResource(R.string.settings_remove)) } })
        }
    }
    if (state.settings.imageSenders.isNotEmpty()) {
        Section(stringResource(R.string.settings_image_senders))
        state.settings.imageSenders.sorted().forEach { a ->
            ListRow(title = a, trailing = { TextButton(onClick = { viewModel.forgetImageSender(a) }) { Text(stringResource(R.string.settings_remove)) } })
        }
    }
    if (state.blocked.isNotEmpty()) {
        Section(stringResource(R.string.settings_blocked))
        state.blocked.forEach { b ->
            ListRow(title = b.address, trailing = { TextButton(onClick = { viewModel.unblock(b.address) }) { Text(stringResource(R.string.settings_unblock)) } })
        }
    }
}

@Composable
private fun SettingsDialogs(dialog: SettingsDialog?, state: SettingsUiState, viewModel: SettingsViewModel, onDismiss: () -> Unit) {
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
        SettingsDialog.IMAGES -> ChoiceDialog(
            title = stringResource(R.string.settings_remote_images),
            options = RemoteImages.entries.map { it to stringResource(it.labelRes()) + "\n" + stringResource(it.detailRes()) },
            selected = s.remoteImages,
            onSelect = pick(viewModel::setRemoteImages),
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
