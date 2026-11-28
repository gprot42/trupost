package io.github.gprot42.trupost.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.SetupBackup
import io.github.gprot42.trupost.core.designsystem.theme.Space
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** Where a backup or restore stands. */
sealed interface BackupState {
    data object Idle : BackupState
    data object Working : BackupState
    data object Saved : BackupState
    data class Restored(val result: SetupBackup.Restored) : BackupState
    data class Failed(val reason: Reason) : BackupState

    enum class Reason { WRONG_PASSPHRASE, NOT_A_BACKUP, OTHER }
}

@HiltViewModel
class BackupViewModel @Inject constructor(private val backup: SetupBackup) : ViewModel() {
    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    fun save(target: Uri, passphrase: String, includeKeys: Boolean) = run {
        backup.write(target, passphrase.toCharArray(), includeKeys)
        BackupState.Saved
    }

    fun restore(source: Uri, passphrase: String) = run { BackupState.Restored(backup.restore(source, passphrase.toCharArray())) }

    fun dismiss() {
        _state.value = BackupState.Idle
    }

    private fun run(work: suspend () -> BackupState) = viewModelScope.launch {
        _state.value = BackupState.Working
        _state.value = runCatching { work() }.getOrElse { e ->
            MailLog.w(TAG, "backup or restore failed", e)
            BackupState.Failed(
                when (e) {
                    is SetupBackup.Failure.WrongPassphrase -> BackupState.Reason.WRONG_PASSPHRASE
                    is SetupBackup.Failure.NotABackup -> BackupState.Reason.NOT_A_BACKUP
                    else -> BackupState.Reason.OTHER
                },
            )
        }
    }

    private companion object {
        const val TAG = "Backup"
    }
}

/** Back up the app's setup to a file, or restore it from one. */
@Composable
internal fun BackupGroup(viewModel: BackupViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf<Ask?>(null) }
    var pending by remember { mutableStateOf<Pending?>(null) }
    val create = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pgp-encrypted"),
    ) { uri ->
        val p = pending
        if (uri != null && p != null) viewModel.save(uri, p.passphrase, p.includeKeys)
        pending = null
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) asking = Ask.Restore(uri)
    }
    SettingsGroup(stringResource(R.string.backup_group), footer = stringResource(R.string.backup_footer)) {
        row { SettingRow(title = stringResource(R.string.backup_title), subtitle = stringResource(R.string.backup_detail), onClick = { asking = Ask.Save }) }
        row {
            SettingRow(
                title = stringResource(R.string.backup_restore),
                subtitle = stringResource(R.string.backup_restore_detail),
                onClick = { open.launch(arrayOf("*/*")) },
            )
        }
    }
    when (val a = asking) {
        Ask.Save -> SaveDialog(
            onSave = { passphrase, keys ->
                asking = null
                pending = Pending(passphrase, keys)
                create.launch("trupost-backup-${LocalDate.now()}.pgp")
            },
            onDismiss = { asking = null },
        )
        is Ask.Restore -> PassphraseDialog(onOk = { asking = null; viewModel.restore(a.uri, it) }, onDismiss = { asking = null })
        null -> Unit
    }
    BackupResult(state, viewModel::dismiss)
}

private sealed interface Ask {
    data object Save : Ask
    data class Restore(val uri: Uri) : Ask
}

private class Pending(val passphrase: String, val includeKeys: Boolean)

@Composable
private fun SaveDialog(onSave: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var keys by remember { mutableStateOf(false) }
    val ok = first.length >= MinPassphrase && first == second
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_title)) },
        text = {
            Column {
                Text(stringResource(R.string.backup_passphrase_help), style = MaterialTheme.typography.bodyMedium)
                Secret(first, { first = it }, stringResource(R.string.backup_passphrase))
                Secret(second, { second = it }, stringResource(R.string.backup_passphrase_again))
                if (second.isNotEmpty() && first != second) {
                    Text(stringResource(R.string.backup_mismatch), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = Space.m).toggleable(keys, role = Role.Checkbox, onValueChange = { keys = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = keys, onCheckedChange = null)
                    Text(stringResource(R.string.backup_include_keys), Modifier.padding(start = Space.s), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(first, keys) }, enabled = ok) { Text(stringResource(R.string.backup_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.backup_cancel)) } },
    )
}

@Composable
private fun PassphraseDialog(onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_restore)) },
        text = {
            Column {
                Text(stringResource(R.string.backup_restore_help), style = MaterialTheme.typography.bodyMedium)
                Secret(passphrase, { passphrase = it }, stringResource(R.string.backup_passphrase))
            }
        },
        confirmButton = { TextButton(onClick = { onOk(passphrase) }, enabled = passphrase.isNotEmpty()) { Text(stringResource(R.string.backup_restore_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.backup_cancel)) } },
    )
}

@Composable
private fun Secret(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(top = Space.s),
    )
}

@Composable
private fun BackupResult(state: BackupState, onDismiss: () -> Unit) {
    val (title, body) = when (state) {
        BackupState.Idle -> return
        BackupState.Working -> stringResource(R.string.backup_working) to null
        BackupState.Saved -> stringResource(R.string.backup_saved) to stringResource(R.string.backup_saved_detail)
        is BackupState.Restored -> stringResource(R.string.backup_restored) to restoredText(state.result)
        is BackupState.Failed -> stringResource(R.string.backup_failed) to stringResource(
            when (state.reason) {
                BackupState.Reason.WRONG_PASSPHRASE -> R.string.backup_wrong_passphrase
                BackupState.Reason.NOT_A_BACKUP -> R.string.backup_not_a_backup
                BackupState.Reason.OTHER -> R.string.backup_error
            },
        )
    }
    AlertDialog(
        onDismissRequest = { if (state != BackupState.Working) onDismiss() },
        title = { Text(title) },
        text = body?.let { { Text(it) } },
        confirmButton = { if (state != BackupState.Working) TextButton(onClick = onDismiss) { Text(stringResource(R.string.backup_ok)) } },
    )
}

@Composable
private fun restoredText(r: SetupBackup.Restored): String = buildList {
    add(stringResource(R.string.backup_restored_detail))
    if (r.accounts.isNotEmpty()) add(stringResource(R.string.backup_restored_accounts, r.accounts.joinToString(", ")))
    if (r.keys > 0) add(stringResource(R.string.backup_restored_keys))
    if (r.missingAccounts.isNotEmpty()) add(stringResource(R.string.backup_missing_accounts, r.missingAccounts.joinToString(", ")))
}.joinToString("\n\n")

private const val MinPassphrase = 8
