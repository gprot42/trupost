package io.github.gprot42.trupost.feature.settings

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.Pgp
import io.github.gprot42.trupost.core.crypto.PgpException
import io.github.gprot42.trupost.core.crypto.PgpPublicKey
import io.github.gprot42.trupost.core.crypto.card.CardInfo
import io.github.gprot42.trupost.core.data.PgpRepository
import io.github.gprot42.trupost.core.data.SecurityKeyRead
import io.github.gprot42.trupost.core.data.SecurityKeySetup
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyCancelledException
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PgpUiState(
    /** Each account's own key, by account ID. */
    val own: Map<String, PgpPublicKey> = emptyMap(),
    /** Keys of other people. */
    val others: List<PgpPublicKey> = emptyList(),
    val working: Boolean = false,
    val importError: PgpImportError? = null,
    /** Accounts whose key is on a security key. */
    val securityKeys: Map<String, SecurityKeySetup> = emptyMap(),
    /** A security key was read, but its certificate isn't on the phone: ask for the public key file. */
    val needsCertificate: CardInfo? = null,
    val securityKeyError: SecurityKeyError? = null,
)

enum class SecurityKeyError { EMPTY, WRONG_CERTIFICATE }

enum class PgpImportError { WRONG_PASSPHRASE, NOT_A_KEY }

@HiltViewModel
class PgpSettingsViewModel @Inject constructor(private val pgp: PgpRepository) : ViewModel() {
    private val _state = MutableStateFlow(PgpUiState())
    val state: StateFlow<PgpUiState> = _state.asStateFlow()

    fun load(accounts: List<Account>) = viewModelScope.launch { refresh(accounts) }

    private suspend fun refresh(accounts: List<Account>) {
        pgp.refresh()
        val own = accounts.mapNotNull { a -> pgp.ownKey(a.id.value)?.let { a.id.value to it } }.toMap()
        val cards = accounts.mapNotNull { a -> pgp.securityKey(a.id.value)?.let { a.id.value to it } }.toMap()
        val mine = own.values.map { it.info.fingerprint }.toSet()
        _state.update {
            it.copy(
                own = own,
                securityKeys = cards,
                others = pgp.knownKeys.value.orEmpty().filter { k -> k.info.fingerprint !in mine },
                working = false,
            )
        }
    }

    /** Reads the security key; if its certificate isn't on the phone, [PgpUiState.needsCertificate] asks for it. */
    fun useSecurityKey(account: Account) = viewModelScope.launch {
        _state.update { it.copy(securityKeyError = null) }
        try {
            when (val read = pgp.setUpSecurityKey(account)) {
                is SecurityKeyRead.Done -> refresh(listOf(account))
                is SecurityKeyRead.NeedsCertificate -> _state.update { it.copy(needsCertificate = read.info) }
                SecurityKeyRead.Empty -> _state.update { it.copy(securityKeyError = SecurityKeyError.EMPTY) }
            }
        } catch (e: SecurityKeyCancelledException) {
            MailLog.i(TAG, "security key set-up cancelled: ${e.message}")
        }
    }

    /** The public key file the person chose for the security key read just before. */
    fun certificateChosen(account: Account, data: ByteArray) = viewModelScope.launch {
        val info = _state.value.needsCertificate ?: return@launch
        val setup = pgp.finishSecurityKey(account, info, listOf(data))
        _state.update { it.copy(needsCertificate = null, securityKeyError = if (setup == null) SecurityKeyError.WRONG_CERTIFICATE else null) }
        if (setup != null) refresh(listOf(account))
    }

    fun dismissSecurityKey() = _state.update { it.copy(needsCertificate = null, securityKeyError = null) }

    fun stopUsingSecurityKey(account: Account) = viewModelScope.launch {
        pgp.stopUsingSecurityKey(account.id.value)
        _state.update { it.copy(own = it.own - account.id.value, securityKeys = it.securityKeys - account.id.value) }
        refresh(listOf(account))
    }

    fun create(account: Account) = viewModelScope.launch {
        _state.update { it.copy(working = true) }
        runCatching { pgp.generate(account) }.onFailure { MailLog.w(TAG, "key generation failed", it) }
        refresh(listOf(account))
    }

    fun addPostQuantum(account: Account) = viewModelScope.launch {
        _state.update { it.copy(working = true) }
        runCatching { pgp.addPostQuantum(account.id.value) }.onFailure { MailLog.w(TAG, "adding a post-quantum subkey failed", it) }
        refresh(listOf(account))
    }

    fun import(account: Account, armored: String, passphrase: String, onDone: () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(working = true, importError = null) }
        val error = try {
            pgp.importSecret(account, armored.trim(), passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
            null
        } catch (e: PgpException.WrongPassphrase) {
            MailLog.i(TAG, "import: ${e.message}")
            PgpImportError.WRONG_PASSPHRASE
        } catch (e: PgpException) {
            MailLog.i(TAG, "import: ${e.message}")
            PgpImportError.NOT_A_KEY
        }
        refresh(listOf(account))
        _state.update { it.copy(importError = error) }
        if (error == null) onDone()
    }

    fun clearImportError() = _state.update { it.copy(importError = null) }

    /** The account's secret key locked with [passphrase], handed to [onReady] to be written to the chosen file. */
    fun backup(account: Account, passphrase: String, onReady: (String) -> Unit) = viewModelScope.launch {
        pgp.backup(account.id.value, passphrase.toCharArray())?.let(onReady)
    }

    fun remove(account: Account) = viewModelScope.launch {
        pgp.removeOwn(account.id.value)
        _state.update { it.copy(own = it.own - account.id.value) }
    }

    fun forget(key: PgpPublicKey, accounts: List<Account>) = viewModelScope.launch {
        pgp.forget(key.info.fingerprint)
        refresh(accounts)
    }

    private companion object {
        const val TAG = "PgpSettings"
    }
}

/** One account's OpenPGP key: create or bring one, share its public half, or remove it. */
@Composable
internal fun PgpSection(account: Account, viewModel: PgpSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(account.id) { viewModel.load(listOf(account)) }
    if (!SecurityKeySection(account, state, viewModel)) PhoneKeySection(account, state, viewModel)
}

/** The account's key kept on this phone: create, import, share, back up or remove it; or move to a security key. */
@Composable
private fun PhoneKeySection(account: Account, state: PgpUiState, viewModel: PgpSettingsViewModel) {
    val context = LocalContext.current
    var importing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var backingUp by remember { mutableStateOf(false) }
    var backupText by remember { mutableStateOf<String?>(null) }
    var importedText by remember { mutableStateOf("") }
    val key = state.own[account.id.value]
    // The system's own "save as" and "open" screens: the app needs no storage permission.
    val saveBackup =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pgp-keys")) { uri ->
            val text = backupText
            backupText = null
            if (uri != null && text != null) {
                val saved = runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }.isSuccess
                Toast.makeText(context, if (saved) R.string.pgp_backup_saved else R.string.pgp_backup_failed, Toast.LENGTH_LONG).show()
            }
        }
    val openKeyFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importedText = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().take(MaxKeyFileBytes).toByteArray().toString(Charsets.UTF_8) }
            }.getOrNull().orEmpty()
        }
    }

    var addingPostQuantum by remember { mutableStateOf(false) }
    if (addingPostQuantum) {
        PostQuantumDialog(onAdd = { addingPostQuantum = false; viewModel.addPostQuantum(account) }, onDismiss = { addingPostQuantum = false })
    }
    SettingsGroup(stringResource(R.string.pgp_title), footer = stringResource(R.string.pgp_footer)) {
        row {
            SettingRow(
                title = stringResource(R.string.security_key_use),
                subtitle = stringResource(R.string.security_key_use_detail),
                enabled = !state.working,
                onClick = { viewModel.useSecurityKey(account) },
            )
        }
        if (key == null) {
            row {
                SettingRow(
                    title = stringResource(if (state.working) R.string.pgp_creating else R.string.pgp_create),
                    subtitle = stringResource(R.string.pgp_create_detail),
                    enabled = !state.working,
                    onClick = { viewModel.create(account) },
                )
            }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_import),
                    subtitle = stringResource(R.string.pgp_import_detail),
                    enabled = !state.working,
                    onClick = { importing = true },
                )
            }
        } else {
            row { SettingRow(title = stringResource(R.string.pgp_your_key), subtitle = Pgp.formatFingerprint(key.info.fingerprint)) }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_share),
                    subtitle = stringResource(R.string.pgp_share_detail),
                    onClick = { sharePublicKey(context, key) },
                )
            }
            row {
                if (key.info.postQuantum) {
                    SettingRow(title = stringResource(R.string.pgp_pq_on), subtitle = stringResource(R.string.pgp_pq_on_detail))
                } else {
                    SettingRow(
                        title = stringResource(R.string.pgp_pq_add),
                        subtitle = stringResource(R.string.pgp_pq_add_detail),
                        onClick = { addingPostQuantum = true },
                    )
                }
            }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_backup),
                    subtitle = stringResource(R.string.pgp_backup_detail),
                    onClick = { backingUp = true },
                )
            }
            row {
                SettingRow(
                    title = stringResource(R.string.pgp_remove),
                    subtitle = stringResource(R.string.pgp_remove_detail),
                    onClick = { removing = true },
                )
            }
        }
    }

    if (importing) {
        ImportKeyDialog(
            text = importedText,
            onText = { importedText = it },
            onChooseFile = { openKeyFile.launch(arrayOf("*/*")) },
            error = state.importError,
            working = state.working,
            onImport = { text, pass ->
                viewModel.import(account, text, pass) {
                    importing = false
                    importedText = ""
                }
            },
            onDismiss = {
                importing = false
                importedText = ""
                viewModel.clearImportError()
            },
        )
    }
    if (backingUp) {
        BackupDialog(
            onBackup = { passphrase ->
                backingUp = false
                viewModel.backup(account, passphrase) { text ->
                    backupText = text
                    saveBackup.launch("${account.email.substringBefore('@')}-secret-key.asc")
                }
            },
            onDismiss = { backingUp = false },
        )
    }
    if (removing) RemoveKeyDialog(onRemove = { removing = false; viewModel.remove(account) }, onDismiss = { removing = false })
}

@Composable
private fun RemoveKeyDialog(onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pgp_remove)) },
        text = { Text(stringResource(R.string.pgp_remove_confirm)) },
        confirmButton = { TextButton(onClick = onRemove) { Text(stringResource(R.string.settings_remove)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun PostQuantumDialog(onAdd: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pgp_pq_add)) },
        text = { Text(stringResource(R.string.pgp_pq_confirm)) },
        confirmButton = { TextButton(onClick = onAdd) { Text(stringResource(R.string.pgp_pq_confirm_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pgp_pq_cancel)) } },
    )
}

/**
 * The account's key on a security key, if it has one (then this is the whole section, and true is returned), and
 * the dialogs of setting one up.
 */
@Composable
private fun SecurityKeySection(account: Account, state: PgpUiState, viewModel: PgpSettingsViewModel): Boolean {
    val context = LocalContext.current
    val chooseCertificate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val data = uri?.let {
            runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes().take(MaxKeyFileBytes).toByteArray() } }.getOrNull()
        }
        if (data != null) viewModel.certificateChosen(account, data) else viewModel.dismissSecurityKey()
    }
    var stopping by remember { mutableStateOf(false) }
    SecurityKeyDialogs(
        state = state,
        stopping = stopping,
        onChooseFile = { chooseCertificate.launch(arrayOf("*/*")) },
        onStop = { stopping = false; viewModel.stopUsingSecurityKey(account) },
        onDismiss = { stopping = false; viewModel.dismissSecurityKey() },
    )
    val card = state.securityKeys[account.id.value] ?: return false
    SettingsGroup(stringResource(R.string.pgp_title), footer = stringResource(R.string.security_key_footer)) {
        row { SettingRow(title = stringResource(R.string.pgp_your_key), subtitle = Pgp.formatFingerprint(card.certificate.info.fingerprint)) }
        row { SettingRow(title = stringResource(R.string.security_key_in_use), subtitle = stringResource(R.string.security_key_serial, card.serial)) }
        row {
            SettingRow(
                title = stringResource(R.string.pgp_share),
                subtitle = stringResource(R.string.pgp_share_detail),
                onClick = { sharePublicKey(context, card.certificate) },
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.security_key_stop),
                subtitle = stringResource(R.string.security_key_stop_detail),
                onClick = { stopping = true },
            )
        }
    }
    return true
}

/** Asking for the public key file of a security key just read, what went wrong, and confirming "stop using". */
@Composable
private fun SecurityKeyDialogs(state: PgpUiState, stopping: Boolean, onChooseFile: () -> Unit, onStop: () -> Unit, onDismiss: () -> Unit) {
    val message = when {
        state.needsCertificate != null -> R.string.security_key_need_certificate
        state.securityKeyError == SecurityKeyError.EMPTY -> R.string.security_key_empty
        state.securityKeyError == SecurityKeyError.WRONG_CERTIFICATE -> R.string.security_key_wrong_certificate
        stopping -> R.string.security_key_stop_confirm
        else -> return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (stopping) R.string.security_key_stop else R.string.security_key_use)) },
        text = { Text(stringResource(message)) },
        confirmButton = {
            when {
                state.needsCertificate != null -> TextButton(onClick = onChooseFile) { Text(stringResource(R.string.security_key_choose_file)) }
                stopping -> TextButton(onClick = onStop) { Text(stringResource(R.string.security_key_stop)) }
                else -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.security_key_ok)) }
            }
        },
        dismissButton = {
            if (state.needsCertificate != null || stopping) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
            }
        },
    )
}

/** Other people's keys, with a way to forget one. Shown with the other per-person lists. */
@Composable
internal fun PgpKnownKeys(accounts: List<Account>, viewModel: PgpSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(accounts.map { it.id }) { viewModel.load(accounts) }
    val remove = stringResource(R.string.settings_remove)
    val postQuantum = stringResource(R.string.pgp_pq_tag)
    SettingsGroup(stringResource(R.string.pgp_known_keys)) {
        state.others.forEach { key ->
            row {
                val who = key.info.emails.firstOrNull() ?: key.info.userIds.firstOrNull().orEmpty()
                PersonRow(if (key.info.postQuantum) "$who · $postQuantum" else who, remove) { viewModel.forget(key, accounts) }
            }
        }
    }
}

@Composable
private fun ImportKeyDialog(
    text: String,
    onText: (String) -> Unit,
    onChooseFile: () -> Unit,
    error: PgpImportError?,
    working: Boolean,
    onImport: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pgp_import)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.pgp_import_help))
                OutlinedTextField(
                    value = text, onValueChange = onText, label = { Text(stringResource(R.string.pgp_import_key)) },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp),
                )
                TextButton(onClick = onChooseFile) { Text(stringResource(R.string.pgp_import_file)) }
                OutlinedTextField(
                    value = passphrase, onValueChange = { passphrase = it }, label = { Text(stringResource(R.string.pgp_import_passphrase)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        stringResource(if (it == PgpImportError.WRONG_PASSPHRASE) R.string.pgp_import_wrong else R.string.pgp_import_not_key),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport(text, passphrase) }, enabled = !working && text.isNotBlank()) {
                Text(stringResource(R.string.pgp_import_use))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** Asks for the passphrase that will lock the backup, twice, because a typo would make the backup useless. */
@Composable
private fun BackupDialog(onBackup: (String) -> Unit, onDismiss: () -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val ok = first.length >= MinPassphrase && first == second
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pgp_backup)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.pgp_backup_help))
                listOf(first to R.string.pgp_backup_passphrase, second to R.string.pgp_backup_again).forEachIndexed { i, (value, label) ->
                    OutlinedTextField(
                        value = value, onValueChange = { if (i == 0) first = it else second = it }, label = { Text(stringResource(label)) },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (second.isNotEmpty() && first != second) {
                    Text(stringResource(R.string.pgp_backup_mismatch), color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onBackup(first) }, enabled = ok) { Text(stringResource(R.string.pgp_backup_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

private const val MinPassphrase = 8
private const val MaxKeyFileBytes = 200_000

/** Hands the public key to Android's share sheet: mail it (from this app too), message it, or copy it. */
private fun sharePublicKey(context: Context, key: PgpPublicKey) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.pgp_share_subject))
        .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.pgp_share_text) + "\n\n" + key.armored)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.pgp_share)))
}
