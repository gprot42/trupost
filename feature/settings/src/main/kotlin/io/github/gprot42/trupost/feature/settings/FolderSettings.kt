package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.FolderEditResult
import io.github.gprot42.trupost.core.data.FolderRepository
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.MailFolder
import io.github.gprot42.trupost.core.model.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class FolderSettingsViewModel @Inject constructor(private val repo: FolderRepository) : ViewModel() {
    private val account = MutableStateFlow<Account?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val folders: StateFlow<List<MailFolder>> = account.filterNotNull().flatMapLatest { repo.observe(it.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    /** The last change's outcome, until the screen has shown it. */
    private val _result = MutableStateFlow<FolderEditResult?>(null)
    val result: StateFlow<FolderEditResult?> = _result.asStateFlow()

    fun canEdit(account: Account) = repo.canEdit(account)

    fun load(account: Account) {
        if (this.account.value?.id == account.id) return
        this.account.value = account
        viewModelScope.launch { repo.refresh(account) }
    }

    fun create(account: Account, name: String) = run { repo.create(account, name) }
    fun rename(account: Account, folder: MailFolder, name: String) = run { repo.rename(account, folder.labelId, name) }
    fun delete(account: Account, folder: MailFolder) = run { repo.delete(account, folder.labelId) }
    fun shown() { _result.value = null }

    private fun run(block: suspend () -> FolderEditResult) {
        if (_working.value) return
        _working.value = true
        viewModelScope.launch {
            try {
                _result.value = block()
            } finally {
                _working.value = false
            }
        }
    }
}

private sealed interface FolderDialog {
    data object New : FolderDialog
    data class Choose(val folder: MailFolder) : FolderDialog
    data class Rename(val folder: MailFolder) : FolderDialog
    data class Delete(val folder: MailFolder) : FolderDialog
}

/**
 * Your own folders (labels on Gmail): make new ones, rename them, and remove empty ones. The change is made on the
 * server, so other mail apps see it too. Not for POP3, which has only an inbox.
 */
@Composable
internal fun FolderSection(account: Account, viewModel: FolderSettingsViewModel = hiltViewModel()) {
    if (!viewModel.canEdit(account)) return
    LaunchedEffect(account.id) { viewModel.load(account) }
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    var dialog by androidx.compose.runtime.remember { mutableStateOf<FolderDialog?>(null) }
    val labels = account.provider == Provider.GMAIL
    val mine = folders.filter { it.accountId == account.id }

    val newTitle = stringResource(if (labels) R.string.folders_new_label else R.string.folders_new)
    val renameDetail = stringResource(R.string.folders_tap_to_change)
    SettingsGroup(
        stringResource(if (labels) R.string.folders_labels_title else R.string.folders_title),
        footer = stringResource(if (labels) R.string.folders_labels_footer else R.string.folders_footer),
    ) {
        mine.forEach { folder ->
            row { SettingRow(title = folder.name, subtitle = renameDetail, enabled = !working, onClick = { dialog = FolderDialog.Choose(folder) }) }
        }
        row {
            SettingRow(
                title = newTitle,
                icon = MailIcons.Plus,
                enabled = !working,
                trailing = if (working) {
                    { CircularProgressIndicator(Modifier.padding(Space.xs)) }
                } else {
                    null
                },
                onClick = { dialog = FolderDialog.New },
            )
        }
    }

    FolderDialogs(dialog, labels, account, viewModel, onDialog = { dialog = it })
    result?.let { FolderResultDialog(it, labels, onDismiss = viewModel::shown) }
}

@Composable
private fun FolderDialogs(dialog: FolderDialog?, labels: Boolean, account: Account, viewModel: FolderSettingsViewModel, onDialog: (FolderDialog?) -> Unit) {
    when (dialog) {
        null -> Unit
        FolderDialog.New -> FolderNameDialog(
            title = stringResource(if (labels) R.string.folders_new_label else R.string.folders_new),
            initial = "",
            onSave = { viewModel.create(account, it); onDialog(null) },
            onDismiss = { onDialog(null) },
        )
        is FolderDialog.Choose -> AlertDialog(
            onDismissRequest = { onDialog(null) },
            title = { Text(dialog.folder.name) },
            confirmButton = { TextButton(onClick = { onDialog(FolderDialog.Rename(dialog.folder)) }) { Text(stringResource(R.string.folders_rename)) } },
            dismissButton = {
                TextButton(onClick = { onDialog(FolderDialog.Delete(dialog.folder)) }) {
                    Text(stringResource(R.string.folders_delete), color = MaterialTheme.colorScheme.error)
                }
            },
        )
        is FolderDialog.Rename -> FolderNameDialog(
            title = stringResource(R.string.folders_rename_title, dialog.folder.name),
            initial = dialog.folder.name,
            onSave = { viewModel.rename(account, dialog.folder, it); onDialog(null) },
            onDismiss = { onDialog(null) },
        )
        is FolderDialog.Delete -> AlertDialog(
            onDismissRequest = { onDialog(null) },
            title = { Text(stringResource(R.string.folders_delete_title, dialog.folder.name)) },
            text = { Text(stringResource(if (labels) R.string.folders_delete_label_body else R.string.folders_delete_body)) },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(account, dialog.folder); onDialog(null) }) {
                    Text(stringResource(R.string.folders_delete), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = { TextButton(onClick = { onDialog(null) }) { Text(stringResource(R.string.account_cancel)) } },
        )
    }
}

@Composable
private fun FolderNameDialog(title: String, initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // The old name starts selected, so typing replaces it.
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val clean = name.text.trim()
    val focus = androidx.compose.runtime.remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.folders_name)) },
                    modifier = Modifier.focusRequester(focus),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = clean.isNotEmpty() && clean != initial.trim(), onClick = { onSave(clean) }) { Text(stringResource(R.string.folders_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.account_cancel)) } },
    )
}

@Composable
private fun FolderResultDialog(result: FolderEditResult, labels: Boolean, onDismiss: () -> Unit) {
    val text = when (result) {
        is FolderEditResult.Done -> stringResource(if (labels) R.string.folders_done_label else R.string.folders_done)
        FolderEditResult.Exists -> stringResource(R.string.folders_exists)
        FolderEditResult.NotEmpty -> stringResource(R.string.folders_not_empty)
        FolderEditResult.SignInAgain -> stringResource(R.string.folders_sign_in)
        is FolderEditResult.Failed -> stringResource(R.string.folders_failed, result.reason)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.folders_ok)) } },
    )
}
