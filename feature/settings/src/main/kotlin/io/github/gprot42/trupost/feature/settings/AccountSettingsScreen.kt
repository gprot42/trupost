package io.github.gprot42.trupost.feature.settings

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
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.MailSettings
import io.github.gprot42.trupost.core.data.Notifier
import io.github.gprot42.trupost.core.data.NotifyMode
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.theme.Tint
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.Provider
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

    fun addAlias(account: Account, alias: EmailAddress) = viewModelScope.launch {
        accounts.setAliases(accountId, (account.aliases.filterNot { it.address.equals(alias.address, true) } + alias))
    }

    fun removeAlias(account: Account, alias: EmailAddress) = viewModelScope.launch {
        accounts.setAliases(accountId, account.aliases - alias)
        settingsRepo.setAliasSignature(alias.address, "")
    }

    /** Signatures of the send-as addresses that have their own, by lowercase address. */
    val aliasSignatures = settingsRepo.aliasSignatures.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun setAliasSignature(alias: EmailAddress, text: String) = viewModelScope.launch { settingsRepo.setAliasSignature(alias.address, text) }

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
    onAutoReply: (AccountId) -> Unit = {},
    viewModel: AccountSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<AccountDialog?>(null) }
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
                val imap = account.provider in SERVER_ACCOUNTS
                Notice(
                    text = stringResource(if (imap) R.string.account_server_reauth else R.string.account_reauth_oauth),
                    tone = NoticeTone.Warning,
                    actionLabel = stringResource(R.string.account_sign_in_again),
                    onAction = { if (imap) onEditServer(account.id) else onSignInAgain() },
                    modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
                )
            }

            IdentityFields(account, viewModel)

            AliasSection(
                account,
                signatures = viewModel.aliasSignatures.collectAsStateWithLifecycle().value,
                onAdd = { dialog = AccountDialog.ALIAS },
                onRemove = { viewModel.removeAlias(account, it) },
                onSignature = viewModel::setAliasSignature,
            )

            NotificationSection(
                account = account,
                notifyLabel = state.ownNotifyMode?.let { stringResource(it.labelRes()) }
                    ?: stringResource(R.string.account_notify_same, stringResource(state.settings.notifyMode.labelRes())),
                onNotify = { dialog = AccountDialog.NOTIFY },
                onAutoReply = { onAutoReply(account.id) },
                onSound = { runCatching { context.startActivity(viewModel.soundSettings(account)) } },
            )

            if (!account.needsReauth) FolderSection(account)

            PgpSection(account)
            SmimeSection(account)
            ExportSection(account)

            ConnectionSection(account, onEditServer)

            SettingsGroup {
                row {
                    SettingRow(
                        title = stringResource(if (state.removing) R.string.account_removing else R.string.account_remove),
                        subtitle = stringResource(R.string.account_remove_detail),
                        icon = MailIcons.Trash,
                        tint = Tint(MaterialTheme.colorScheme.onErrorContainer, MaterialTheme.colorScheme.errorContainer),
                        titleColor = MaterialTheme.colorScheme.error,
                        enabled = !state.removing,
                        onClick = { dialog = AccountDialog.REMOVE },
                    )
                }
            }
            Spacer(Modifier.height(Space.xxl))
        }

        AccountDialogs(dialog, state, account, viewModel, onDone = { dialog = null })
    }
}

/** IMAP and POP3: the server settings, and what the server does for this account. */
@Composable
private fun ConnectionSection(account: Account, onEditServer: (AccountId) -> Unit) {
    if (account.provider !in SERVER_ACCOUNTS) return
    SettingsGroup(stringResource(R.string.account_connection)) {
        row {
            SettingRow(
                title = stringResource(R.string.account_server),
                subtitle = stringResource(R.string.account_server_detail),
                chevron = true,
                onClick = { onEditServer(account.id) },
            )
        }
        if (account.provider == Provider.POP3) row { Pop3RemovalRow(account) }
        if (account.provider == Provider.IMAP && !account.needsReauth) row { ServerRulesRow(account) }
    }
}

@Composable
private fun IdentityFields(account: Account, viewModel: AccountSettingsViewModel) {
    // Local copies so typing isn't fighting the database round-trip.
    var name by rememberSaveable(account.id.value) { mutableStateOf(account.displayName.orEmpty()) }
    var signature by rememberSaveable(account.id.value) { mutableStateOf(account.signature) }
    GroupLabel(stringResource(R.string.account_identity), Modifier.padding(start = Space.l, top = Space.l))
    OutlinedTextField(
        value = name,
        onValueChange = { name = it; viewModel.setSenderName(it) },
        label = { Text(stringResource(R.string.account_sender_name)) },
        supportingText = { Text(stringResource(R.string.account_sender_name_hint, account.email)) },
        singleLine = true,
        shape = FieldShape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
    )
    OutlinedTextField(
        value = signature,
        onValueChange = { signature = it; viewModel.setSignature(it) },
        label = { Text(stringResource(R.string.account_signature)) },
        placeholder = { Text(stringResource(R.string.settings_signature_hint)) },
        minLines = 2,
        shape = FieldShape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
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

/**
 * Other addresses this account sends from. Gmail's come from its "Send mail as" settings (verified there); for IMAP
 * you add them here, and your provider must accept them. Outlook needs "Send as" rights set by an administrator,
 * which apps can't see, so it isn't offered.
 */
@Composable
private fun AliasSection(
    account: Account,
    signatures: Map<String, String>,
    onAdd: () -> Unit,
    onRemove: (EmailAddress) -> Unit,
    onSignature: (EmailAddress, String) -> Unit,
) {
    var signing by remember { mutableStateOf<EmailAddress?>(null) }
    signing?.let { alias ->
        AliasSignatureDialog(
            alias,
            current = signatures[alias.address.lowercase()].orEmpty(),
            onSave = { onSignature(alias, it); signing = null },
            onDismiss = { signing = null },
        )
    }
    val ownSignature = stringResource(R.string.account_alias_signature_own)
    val sameSignature = stringResource(R.string.account_alias_signature_same)
    if (account.provider !in SERVER_ACCOUNTS && account.provider != Provider.GMAIL) return
    val editable = account.provider in SERVER_ACCOUNTS
    val remove = stringResource(R.string.settings_remove)
    val noteRes = if (account.aliases.isEmpty()) R.string.account_aliases_gmail_none else R.string.account_aliases_gmail
    val gmailNote = stringResource(noteRes)
    if (!editable && account.aliases.isEmpty()) {
        GroupLabel(stringResource(R.string.account_aliases), Modifier.padding(start = Space.l, top = Space.l))
        GroupNote(gmailNote)
        return
    }
    SettingsGroup(stringResource(R.string.account_aliases), footer = if (editable) null else gmailNote) {
        account.aliases.forEach { alias ->
            row {
                SettingRow(
                    title = alias.address,
                    // Tapping the address edits its signature; the line underneath says which one it uses now.
                    subtitle = listOfNotNull(
                        alias.name,
                        if (alias.address.lowercase() in signatures) ownSignature else sameSignature,
                    ).joinToString(" · "),
                    onClick = { signing = alias },
                    trailing = if (editable) {
                        { TextButton(onClick = { onRemove(alias) }) { Text(remove) } }
                    } else {
                        null
                    },
                )
            }
        }
        if (editable) {
            row {
                SettingRow(
                    title = stringResource(R.string.account_alias_add),
                    subtitle = stringResource(R.string.account_alias_add_detail),
                    icon = MailIcons.Plus,
                    onClick = onAdd,
                )
            }
        }
    }
}

/** A signature for one send-as address. Left empty, the address uses the account's signature. */
@Composable
private fun AliasSignatureDialog(alias: EmailAddress, current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable(alias.address) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_alias_signature_title, alias.address)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 3,
                placeholder = { Text(stringResource(R.string.account_alias_signature_hint)) },
                supportingText = { Text(stringResource(R.string.account_alias_signature_help)) },
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.account_alias_signature_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}

@Composable
private fun AddAliasDialog(onAdd: (EmailAddress) -> Unit, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    val valid = Regex("""[^\s@<>,;]+@[^\s@<>,;]+\.[^\s@<>,;]+""").matches(address.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_alias_add)) },
        text = {
            Column {
                OutlinedTextField(
                    value = address, onValueChange = { address = it }, singleLine = true,
                    label = { Text(stringResource(R.string.account_alias_address)) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.account_alias_name)) },
                    modifier = Modifier.padding(top = Space.s),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onAdd(EmailAddress(address.trim(), name.trim().takeIf { it.isNotEmpty() })) }) {
                Text(stringResource(R.string.account_alias_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}

/** Notifications for this account, its out-of-office reply (where the provider takes one from apps) and sounds. */
@Composable
private fun NotificationSection(
    account: Account,
    notifyLabel: String,
    onNotify: () -> Unit,
    onAutoReply: () -> Unit,
    onSound: () -> Unit,
) {
    SettingsGroup(stringResource(R.string.account_notifications)) {
        row { SettingRow(stringResource(R.string.settings_notify_for), notifyLabel, onClick = onNotify) }
        if (account.provider in setOf(Provider.GMAIL, Provider.MICROSOFT, Provider.JMAP, Provider.IMAP, Provider.EXCHANGE, Provider.DEMO)) {
            row {
                SettingRow(stringResource(R.string.autoreply_row), stringResource(R.string.autoreply_row_detail), chevron = true, onClick = onAutoReply)
            }
        }
        row { SettingRow(stringResource(R.string.account_sound), stringResource(R.string.account_sound_detail), chevron = true, onClick = onSound) }
    }
}

/** This account's notifications: its own choice, or "Same as all accounts". */
@Composable
private fun NotifyModeDialog(state: AccountSettingsState, onSelect: (NotifyMode?) -> Unit, onDismiss: () -> Unit) {
    val same = stringResource(R.string.account_notify_same, stringResource(state.settings.notifyMode.labelRes()))
    ChoiceDialog(
        title = stringResource(R.string.settings_notify_for),
        options = listOf<Pair<NotifyMode?, String>>(null to same) + NotifyMode.entries.map { it to stringResource(it.labelRes()) },
        selected = state.ownNotifyMode,
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

private enum class AccountDialog { NOTIFY, ALIAS, REMOVE }

@Composable
private fun AccountDialogs(dialog: AccountDialog?, state: AccountSettingsState, account: Account, viewModel: AccountSettingsViewModel, onDone: () -> Unit) {
    when (dialog) {
        null -> Unit
        AccountDialog.NOTIFY -> NotifyModeDialog(state, onSelect = { viewModel.setNotifyMode(it); onDone() }, onDismiss = onDone)
        AccountDialog.ALIAS -> AddAliasDialog(onAdd = { viewModel.addAlias(account, it); onDone() }, onDismiss = onDone)
        AccountDialog.REMOVE -> RemoveDialog(account, onConfirm = { onDone(); viewModel.remove() }, onDismiss = onDone)
    }
}

private val FieldShape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)

/** Accounts set up with a server address and a password (IMAP or POP3), whose settings can be edited here. */
private val SERVER_ACCOUNTS = setOf(Provider.IMAP, Provider.POP3)
