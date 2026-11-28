package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.MailSettings
import io.github.gprot42.trupost.core.data.NetworkCheck
import io.github.gprot42.trupost.core.data.ProxyMode
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.designsystem.theme.Space
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where a connection check stands: not run, running, or its answer. */
sealed interface CheckState {
    data object Idle : CheckState
    data object Running : CheckState
    data class Done(val result: NetworkCheck.Result) : CheckState
}

@HiltViewModel
class NetworkSettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val check: NetworkCheck,
) : ViewModel() {
    val settings: StateFlow<MailSettings> = repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MailSettings())

    private val _check = MutableStateFlow<CheckState>(CheckState.Idle)
    val checkState: StateFlow<CheckState> = _check.asStateFlow()

    fun setProxy(mode: ProxyMode, host: String, port: Int) = viewModelScope.launch {
        repo.setProxy(mode, host, port)
        _check.value = CheckState.Idle
    }

    fun runCheck() = viewModelScope.launch {
        _check.value = CheckState.Running
        _check.value = CheckState.Done(check.run())
    }
}

/**
 * The network part of Privacy and security: whether connections go through Tor (Orbot) or another proxy, a way to
 * check that it works, and what it doesn't cover.
 */
@Composable
internal fun NetworkGroup(viewModel: NetworkSettingsViewModel = hiltViewModel()) {
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val check by viewModel.checkState.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    if (choosing) {
        ProxyDialog(s, onSave = { mode, host, port -> choosing = false; viewModel.setProxy(mode, host, port) }, onDismiss = { choosing = false })
    }
    SettingsGroup(stringResource(R.string.net_title), footer = stringResource(R.string.net_footer)) {
        row {
            SettingRow(
                title = stringResource(R.string.net_route),
                subtitle = routeText(s),
                onClick = { choosing = true },
            )
        }
        if (s.proxyMode != ProxyMode.OFF) {
            row {
                SettingRow(
                    title = stringResource(R.string.net_check),
                    subtitle = checkText(check),
                    onClick = if (check == CheckState.Running) null else ({ viewModel.runCheck() }),
                )
            }
        }
    }
}

@Composable
private fun routeText(s: MailSettings): String = when (s.proxyMode) {
    ProxyMode.OFF -> stringResource(R.string.net_mode_off)
    ProxyMode.TOR -> stringResource(R.string.net_mode_tor)
    ProxyMode.CUSTOM -> stringResource(R.string.net_mode_custom_set, "${s.proxyHost}:${s.proxyPort}")
}

@Composable
private fun checkText(check: CheckState): String = when (check) {
    CheckState.Idle -> stringResource(R.string.net_check_detail)
    CheckState.Running -> stringResource(R.string.net_check_running)
    is CheckState.Done -> when (check.result) {
        NetworkCheck.Result.TOR -> stringResource(R.string.net_check_tor)
        NetworkCheck.Result.NOT_TOR -> stringResource(R.string.net_check_not_tor)
        NetworkCheck.Result.FAILED -> stringResource(R.string.net_check_failed)
    }
}

@Composable
private fun ProxyDialog(s: MailSettings, onSave: (ProxyMode, String, Int) -> Unit, onDismiss: () -> Unit) {
    var mode by rememberSaveable { mutableStateOf(s.proxyMode) }
    var host by rememberSaveable { mutableStateOf(s.proxyHost) }
    var port by rememberSaveable { mutableStateOf(s.proxyPort.toString()) }
    val portNumber = port.toIntOrNull()?.takeIf { it in 1..MaxPort }
    val valid = mode != ProxyMode.CUSTOM || (host.isNotBlank() && portNumber != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.net_route)) },
        text = {
            Column {
                ModeOption(ProxyMode.OFF, mode, R.string.net_mode_off, R.string.net_mode_off_detail) { mode = it }
                ModeOption(ProxyMode.TOR, mode, R.string.net_mode_tor, R.string.net_mode_tor_detail) { mode = it }
                ModeOption(ProxyMode.CUSTOM, mode, R.string.net_mode_custom, R.string.net_mode_custom_detail) { mode = it }
                if (mode == ProxyMode.CUSTOM) {
                    OutlinedTextField(
                        value = host, onValueChange = { host = it.trim() }, singleLine = true,
                        label = { Text(stringResource(R.string.net_host)) },
                        modifier = Modifier.fillMaxWidth().padding(top = Space.s),
                    )
                    OutlinedTextField(
                        value = port, onValueChange = { port = it.filter(Char::isDigit).take(PortDigits) }, singleLine = true,
                        label = { Text(stringResource(R.string.net_port)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(mode, host, portNumber ?: s.proxyPort) }, enabled = valid) { Text(stringResource(R.string.net_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.net_cancel)) } },
    )
}

@Composable
private fun ModeOption(value: ProxyMode, current: ProxyMode, title: Int, detail: Int, onPick: (ProxyMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = value == current, role = Role.RadioButton, onClick = { onPick(value) })
            .padding(vertical = Space.xs),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = value == current, onClick = null, modifier = Modifier.padding(top = Space.xs, end = Space.s))
        Column {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val MaxPort = 65_535
private const val PortDigits = 5
