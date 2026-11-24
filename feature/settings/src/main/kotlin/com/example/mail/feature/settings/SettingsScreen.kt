package com.example.mail.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.mail.core.data.AccountRepository
import com.example.mail.core.data.MailRules
import com.example.mail.core.data.MailSettings
import com.example.mail.core.data.NotifyMode
import com.example.mail.core.data.SenderPrefs
import androidx.compose.material3.Switch
import androidx.compose.ui.platform.LocalContext
import com.example.mail.core.security.DeviceAuth
import com.example.mail.core.data.SettingsRepository
import com.example.mail.core.data.SwipeAction
import com.example.mail.core.designsystem.component.LargeTitle
import com.example.mail.core.designsystem.component.ListRow
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.MailTheme
import com.example.mail.core.designsystem.theme.Space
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
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    accounts: AccountRepository,
    private val rules: MailRules,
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
    fun setSignature(id: AccountId, text: String) = viewModelScope.launch { repo.setSignature(id, text) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsRoute(onBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<String?>(null) }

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

            Section(stringResource(R.string.settings_swipe))
            ListRow(
                title = stringResource(R.string.settings_swipe_left),
                subtitle = stringResource(state.settings.swipeLeft.labelRes()),
                onClick = { dialog = "left" },
            )
            ListRow(
                title = stringResource(R.string.settings_swipe_right),
                subtitle = stringResource(state.settings.swipeRight.labelRes()),
                onClick = { dialog = "right" },
            )

            Section(stringResource(R.string.settings_notifications))
            ListRow(
                title = stringResource(R.string.settings_notify_for),
                subtitle = stringResource(state.settings.notifyMode.labelRes()),
                onClick = { dialog = "notify" },
            )
            SwitchRow(
                title = stringResource(R.string.settings_quiet_hours),
                subtitle = stringResource(R.string.settings_quiet_hours_detail, hour(state.settings.quietStart), hour(state.settings.quietEnd)),
                checked = state.settings.quietHoursEnabled,
                onChange = { viewModel.setQuiet(it, state.settings.quietStart, state.settings.quietEnd) },
            )
            if (state.settings.quietHoursEnabled) {
                ListRow(title = stringResource(R.string.settings_quiet_from), subtitle = hour(state.settings.quietStart), onClick = { dialog = "quietStart" })
                ListRow(title = stringResource(R.string.settings_quiet_to), subtitle = hour(state.settings.quietEnd), onClick = { dialog = "quietEnd" })
            }

            Section(stringResource(R.string.settings_security))
            val context = LocalContext.current
            val canLock = remember { DeviceAuth.available(context) }
            SwitchRow(
                title = stringResource(R.string.settings_app_lock),
                subtitle = stringResource(if (canLock) R.string.settings_app_lock_detail else R.string.settings_app_lock_unavailable),
                checked = state.settings.appLockEnabled && canLock,
                onChange = { if (canLock) viewModel.setAppLock(it) },
            )

            Section(stringResource(R.string.settings_screener))
            SwitchRow(
                title = stringResource(R.string.settings_screener_toggle),
                subtitle = stringResource(R.string.settings_screener_detail),
                checked = state.settings.screenerEnabled,
                onChange = viewModel::setScreener,
            )

            Section(stringResource(R.string.settings_sending))
            SwitchRow(
                title = stringResource(R.string.settings_smart_replies),
                subtitle = stringResource(R.string.settings_smart_replies_detail),
                checked = state.settings.smartReplies,
                onChange = viewModel::setSmartReplies,
            )
            ListRow(
                title = stringResource(R.string.settings_undo_send),
                subtitle = pluralStringResource(R.plurals.settings_seconds, state.settings.undoSendSeconds, state.settings.undoSendSeconds),
                onClick = { dialog = "undo" },
            )

            if (state.vips.isNotEmpty()) {
                Section(stringResource(R.string.settings_vips))
                state.vips.forEach { v ->
                    ListRow(title = v.address, trailing = { TextButton(onClick = { viewModel.removeVip(v.address) }) { Text(stringResource(R.string.settings_remove)) } })
                }
            }
            if (state.blocked.isNotEmpty()) {
                Section(stringResource(R.string.settings_blocked))
                state.blocked.forEach { b ->
                    ListRow(title = b.address, trailing = { TextButton(onClick = { viewModel.unblock(b.address) }) { Text(stringResource(R.string.settings_unblock)) } })
                }
            }

            if (state.accounts.isNotEmpty()) {
                Section(stringResource(R.string.settings_signatures))
                state.accounts.forEach { account ->
                    // Local copy so typing isn't fighting the database round-trip.
                    var text by remember(account.id) { mutableStateOf(account.signature) }
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            viewModel.setSignature(account.id, it)
                        },
                        label = { Text(account.email) },
                        placeholder = { Text(stringResource(R.string.settings_signature_hint)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s),
                    )
                }
            }
        }
    }

    when (dialog) {
        "left" -> ChoiceDialog(
            title = stringResource(R.string.settings_swipe_left),
            options = SwipeAction.entries.map { it to stringResource(it.labelRes()) },
            selected = state.settings.swipeLeft,
            onSelect = { viewModel.setSwipeLeft(it); dialog = null },
            onDismiss = { dialog = null },
        )
        "right" -> ChoiceDialog(
            title = stringResource(R.string.settings_swipe_right),
            options = SwipeAction.entries.map { it to stringResource(it.labelRes()) },
            selected = state.settings.swipeRight,
            onSelect = { viewModel.setSwipeRight(it); dialog = null },
            onDismiss = { dialog = null },
        )
        "notify" -> ChoiceDialog(
            title = stringResource(R.string.settings_notify_for),
            options = NotifyMode.entries.map { it to stringResource(it.labelRes()) },
            selected = state.settings.notifyMode,
            onSelect = { viewModel.setNotifyMode(it); dialog = null },
            onDismiss = { dialog = null },
        )
        "quietStart", "quietEnd" -> ChoiceDialog(
            title = stringResource(if (dialog == "quietStart") R.string.settings_quiet_from else R.string.settings_quiet_to),
            options = (0..23).map { it to hour(it) },
            selected = if (dialog == "quietStart") state.settings.quietStart else state.settings.quietEnd,
            onSelect = { h ->
                val s = state.settings
                if (dialog == "quietStart") viewModel.setQuiet(true, h, s.quietEnd) else viewModel.setQuiet(true, s.quietStart, h)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        "undo" -> ChoiceDialog(
            title = stringResource(R.string.settings_undo_send),
            options = MailSettings.UNDO_SEND_CHOICES.map { it to pluralStringResource(R.plurals.settings_seconds, it, it) },
            selected = state.settings.undoSendSeconds,
            onSelect = { viewModel.setUndoSend(it); dialog = null },
            onDismiss = { dialog = null },
        )
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xl, bottom = Space.xs),
    )
}

@Composable
private fun <T> ChoiceDialog(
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
                    androidx.compose.foundation.layout.Row(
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
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(
        title = title,
        subtitle = subtitle,
        trailing = { Switch(checked = checked, onCheckedChange = null) },
        onClick = { onChange(!checked) },
    )
}

private fun hour(h: Int): String = java.time.LocalTime.of(h, 0)
    .format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))

private fun NotifyMode.labelRes() = when (this) {
    NotifyMode.ALL -> R.string.settings_notify_all
    NotifyMode.VIP_ONLY -> R.string.settings_notify_vip
    NotifyMode.OFF -> R.string.settings_notify_off
}

private fun SwipeAction.labelRes() = when (this) {
    SwipeAction.ARCHIVE -> R.string.settings_action_archive
    SwipeAction.DELETE -> R.string.settings_action_delete
    SwipeAction.READ_TOGGLE -> R.string.settings_action_read
    SwipeAction.SNOOZE -> R.string.settings_action_snooze
    SwipeAction.NONE -> R.string.settings_action_none
}
