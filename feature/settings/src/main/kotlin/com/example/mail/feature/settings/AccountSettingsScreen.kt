package com.example.mail.feature.settings

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.mail.core.data.AccountRepository
import com.example.mail.core.data.MailSettings
import com.example.mail.core.data.Notifier
import com.example.mail.core.data.NotifyMode
import com.example.mail.core.data.SettingsRepository
import com.example.mail.core.designsystem.component.LargeTitle
import com.example.mail.core.designsystem.component.ListRow
import com.example.mail.core.designsystem.component.Notice
import com.example.mail.core.designsystem.component.NoticeTone
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.MailTheme
import com.example.mail.core.designsystem.theme.Space
import com.example.mail.core.model.Account
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.Provider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AccountSettingsState(
    val account: Account? = null,
    val settings: MailSettings = MailSettings(),
    val removing: Boolean = false,
    val loaded: Boolean = false,
) {
    /** Null when the account follows the setting for all accounts. */
    val ownNotifyMode: NotifyMode? get() = account?.let { settings.accountNotify[it.id.value] }
}

@HiltViewModel
class AccountSettingsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val accounts: AccountRepository,
    private val settingsRepo: SettingsRepository,
    private val notifier: Notifier,
) : ViewModel() {
    val accountId = AccountId(checkNotNull(savedStateHandle.get<String>(ARG_ACCOUNT_ID)))
    private val removing = MutableStateFlow(false)

    val state = combine(accounts.observe(accountId), settingsRepo.settings, removing) { a, s, r -> AccountSettingsState(a, s, r, loaded = true) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountSettingsState())

    private val _removed = Channel<Unit>(Channel.CONFLATED)
    val removed = _removed.receiveAsFlow()

    fun setSenderName(name: String) = viewModelScope.launch { accounts.setSenderName(accountId, name) }
    fun setSignature(text: String) = viewModelScope.launch { settingsRepo.setSignature(accountId, text) }
    fun setNotifyMode(mode: NotifyMode?) = viewModelScope.launch { settingsRepo.setAccountNotifyMode(accountId, mode) }
    fun soundSettings(account: Account): Intent = notifier.channelSettingsIntent(account)

    fun remove() {
        if (removing.value) return
        removing.value = true
        viewModelScope.launch {
            accounts.remove(accountId)
            _removed.send(Unit)
        }
    }

    companion object {
        const val ARG_ACCOUNT_ID = "accountId"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSettingsRoute(
    onBack: () -> Unit,
    onEditServer: (AccountId) -> Unit,
    onSignInAgain: () -> Unit,
    viewModel: AccountSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var notifyDialog by remember { mutableStateOf(false) }
    var removeDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(Unit) { viewModel.removed.collect { onBack() } }
    // Removed elsewhere (or a stale link): nothing to show.
    LaunchedEffect(state.loaded, state.account, state.removing) { if (state.loaded && state.account == null && !state.removing) onBack() }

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
        val account = state.account ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            LargeTitle(account.email, subtitle = stringResource(account.provider.labelRes()))

            if (account.needsReauth) {
                val imap = account.provider == Provider.IMAP
                Notice(
                    text = stringResource(if (imap) R.string.account_server_reauth else R.string.account_reauth_oauth),
                    tone = NoticeTone.Warning,
                    actionLabel = stringResource(R.string.account_sign_in_again),
                    onAction = { if (imap) onEditServer(account.id) else onSignInAgain() },
                    modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
                )
            }

            IdentityFields(account, viewModel)

            Section(stringResource(R.string.account_notifications))
            ListRow(
                title = stringResource(R.string.settings_notify_for),
                subtitle = state.ownNotifyMode?.let { stringResource(it.labelRes()) }
                    ?: stringResource(R.string.account_notify_same, stringResource(state.settings.notifyMode.labelRes())),
                onClick = { notifyDialog = true },
            )
            ListRow(
                title = stringResource(R.string.account_sound),
                subtitle = stringResource(R.string.account_sound_detail),
                onClick = { runCatching { context.startActivity(viewModel.soundSettings(account)) } },
            )

            if (account.provider == Provider.IMAP) {
                Section(stringResource(R.string.account_connection))
                ListRow(
                    title = stringResource(R.string.account_server),
                    subtitle = stringResource(R.string.account_server_detail),
                    onClick = { onEditServer(account.id) },
                )
            }

            Spacer(Modifier.height(Space.xl))
            ListRow(
                title = stringResource(if (state.removing) R.string.account_removing else R.string.account_remove),
                subtitle = stringResource(R.string.account_remove_detail),
                leading = { Icon(MailIcons.Trash, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                enabled = !state.removing,
                onClick = { removeDialog = true },
            )
        }

        if (notifyDialog) {
            val allAccounts = stringResource(state.settings.notifyMode.labelRes())
            val same = stringResource(R.string.account_notify_same, allAccounts)
            ChoiceDialog(
                title = stringResource(R.string.settings_notify_for),
                options = listOf<Pair<NotifyMode?, String>>(null to same) + NotifyMode.entries.map { it to stringResource(it.labelRes()) },
                selected = state.ownNotifyMode,
                onSelect = { viewModel.setNotifyMode(it); notifyDialog = false },
                onDismiss = { notifyDialog = false },
            )
        }
        if (removeDialog) RemoveDialog(account, onConfirm = { removeDialog = false; viewModel.remove() }, onDismiss = { removeDialog = false })
    }
}

@Composable
private fun IdentityFields(account: Account, viewModel: AccountSettingsViewModel) {
    // Local copies so typing isn't fighting the database round-trip.
    var name by rememberSaveable(account.id.value) { mutableStateOf(account.displayName.orEmpty()) }
    var signature by rememberSaveable(account.id.value) { mutableStateOf(account.signature) }
    OutlinedTextField(
        value = name,
        onValueChange = { name = it; viewModel.setSenderName(it) },
        label = { Text(stringResource(R.string.account_sender_name)) },
        supportingText = { Text(stringResource(R.string.account_sender_name_hint, account.email)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s),
    )
    OutlinedTextField(
        value = signature,
        onValueChange = { signature = it; viewModel.setSignature(it) },
        label = { Text(stringResource(R.string.account_signature)) },
        placeholder = { Text(stringResource(R.string.settings_signature_hint)) },
        minLines = 2,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s),
    )
}

@Composable
private fun RemoveDialog(account: Account, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_remove_title, account.email)) },
        text = {
            Column {
                Text(stringResource(R.string.account_remove_body))
                Text(stringResource(R.string.account_remove_body_drafts), Modifier.padding(top = Space.s))
                if (account.provider == Provider.GMAIL) {
                    Text(stringResource(R.string.account_remove_body_gmail), Modifier.padding(top = Space.s))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.account_remove_confirm), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}
