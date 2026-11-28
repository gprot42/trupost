package io.github.gprot42.trupost.feature.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.data.FolderRepository
import io.github.gprot42.trupost.core.data.MailExport
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.SystemLabels
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** Exporting: nothing yet, choosing a folder, writing (with progress), or finished. */
sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val done: Int, val total: Int) : ExportState
    data class Finished(val written: Int, val failed: Int) : ExportState
    data object Failed : ExportState
}

/** A folder you can export: its label, or null for every message of the account. */
data class ExportChoice(val labelId: String?, val name: String?)

@HiltViewModel
class ExportViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val export: MailExport,
    private val folders: FolderRepository,
) : ViewModel() {
    private val accountId =
        AccountId(checkNotNull(savedStateHandle.get<String>(AccountSettingsViewModel.ARG_ACCOUNT_ID)))
    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state.asStateFlow()
    private var job: Job? = null

    /** Inbox, Sent, the account's own folders and labels, and everything; named ones come with their name. */
    suspend fun choices(): List<ExportChoice> =
        listOf(ExportChoice(null, null), ExportChoice(SystemLabels.INBOX, null), ExportChoice(SystemLabels.SENT, null)) +
            folders.forAccount(accountId).map { ExportChoice(it.labelId, it.name) }

    fun start(choice: ExportChoice, target: Uri) {
        job = viewModelScope.launch {
            _state.value = ExportState.Running(0, export.count(accountId, choice.labelId))
            _state.value = runCatching {
                export.export(accountId, choice.labelId, target) { p -> _state.value = ExportState.Running(p.done, p.total) }
            }.fold(
                onSuccess = { ExportState.Finished(it.total - it.failed, it.failed) },
                onFailure = { MailLog.w(TAG, "export failed", it); ExportState.Failed },
            )
        }
    }

    fun cancel() {
        job?.cancel()
        _state.value = ExportState.Idle
    }

    fun dismiss() {
        _state.value = ExportState.Idle
    }

    private companion object {
        const val TAG = "Export"
    }
}

/** "Export mail to a file": pick a folder, pick where to save, and wait while each message is fetched. */
@Composable
internal fun ExportSection(account: Account, viewModel: ExportViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choices by remember { mutableStateOf<List<ExportChoice>?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<ExportChoice?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/mbox")) { uri ->
        val c = chosen
        if (uri != null && c != null) viewModel.start(c, uri)
    }
    LaunchedEffect(choosing) { if (choosing && choices == null) choices = viewModel.choices() }
    SettingsGroup(stringResource(R.string.export_group)) {
        row {
            SettingRow(
                title = stringResource(R.string.export_title),
                subtitle = stringResource(R.string.export_detail),
                onClick = { choosing = true },
            )
        }
    }
    val options = choices
    if (choosing && options != null) {
        val all = stringResource(R.string.export_all)
        val inbox = stringResource(R.string.export_inbox)
        val sent = stringResource(R.string.export_sent)
        ChoiceDialog<ExportChoice?>(
            title = stringResource(R.string.export_which),
            options = options.map { c ->
                c to (c.name ?: when (c.labelId) { null -> all; SystemLabels.INBOX -> inbox; else -> sent })
            },
            selected = null,
            onSelect = { picked ->
                val c = picked ?: return@ChoiceDialog
                choosing = false
                chosen = c
                val folder = (c.name ?: c.labelId ?: "all").lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                save.launch("${account.email}-$folder-${LocalDate.now()}.mbox")
            },
            onDismiss = { choosing = false },
        )
    }
    ExportDialogs(state, viewModel)
}

/** Progress while exporting, and the result afterwards. */
@Composable
private fun ExportDialogs(state: ExportState, viewModel: ExportViewModel) {
    val context = LocalContext.current
    when (val s = state) {
        is ExportState.Running -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.export_running)) },
            text = {
                Column {
                    Text(stringResource(R.string.export_progress, s.done, s.total))
                    LinearProgressIndicator(
                        progress = { if (s.total == 0) 0f else s.done.toFloat() / s.total },
                        modifier = Modifier.fillMaxWidth().padding(top = Space.m),
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = viewModel::cancel) { Text(stringResource(R.string.export_cancel)) } },
        )
        is ExportState.Finished -> AlertDialog(
            onDismissRequest = viewModel::dismiss,
            title = { Text(stringResource(R.string.export_done)) },
            text = {
                Column {
                    Text(pluralStringResource(R.plurals.export_written, s.written, s.written))
                    if (s.failed > 0) Text(pluralStringResource(R.plurals.export_failed, s.failed, s.failed), Modifier.padding(top = Space.s))
                }
            },
            confirmButton = { TextButton(onClick = viewModel::dismiss) { Text(stringResource(R.string.export_ok)) } },
        )
        ExportState.Failed -> {
            LaunchedEffect(Unit) {
                Toast.makeText(context, R.string.export_error, Toast.LENGTH_LONG).show()
                viewModel.dismiss()
            }
        }
        ExportState.Idle -> Unit
    }
}
