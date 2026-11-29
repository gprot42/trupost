package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.data.ServerRules
import io.github.gprot42.trupost.core.data.ServerRulesResult
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Whether the account's server can run rules; CHECKING while it is being asked. */
enum class ServerRulesSupport { CHECKING, AVAILABLE, UNAVAILABLE }

@HiltViewModel
class ServerRulesViewModel @Inject constructor(
    private val rules: ServerRules,
    settings: SettingsRepository,
) : ViewModel() {
    private val _support = MutableStateFlow(ServerRulesSupport.CHECKING)
    val support: StateFlow<ServerRulesSupport> = _support.asStateFlow()

    val onAccounts: StateFlow<Set<String>> = settings.settings.map { it.serverRuleAccounts }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    private val _result = MutableStateFlow<ServerRulesResult?>(null)
    val result: StateFlow<ServerRulesResult?> = _result.asStateFlow()

    private var checked: String? = null

    fun check(account: Account) {
        if (checked == account.id.value) return
        checked = account.id.value
        viewModelScope.launch { _support.value = if (rules.available(account)) ServerRulesSupport.AVAILABLE else ServerRulesSupport.UNAVAILABLE }
    }

    fun set(account: Account, on: Boolean) {
        if (_working.value) return
        _working.value = true
        viewModelScope.launch {
            val done = rules.setEnabled(account, on)
            _working.value = false
            if (done != ServerRulesResult.Done) _result.value = done
        }
    }

    fun shown() {
        _result.value = null
    }
}

/**
 * IMAP only: whether the server runs your sorting rules as mail arrives (Sieve), rather than only the phone after
 * each sync. Asks the server first and says plainly when it can't.
 */
@Composable
internal fun ServerRulesRow(account: Account, viewModel: ServerRulesViewModel = hiltViewModel()) {
    LaunchedEffect(account.id) { viewModel.check(account) }
    val support by viewModel.support.collectAsStateWithLifecycle()
    val on = account.id.value in viewModel.onAccounts.collectAsStateWithLifecycle().value
    val working by viewModel.working.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    SettingRow(
        title = stringResource(R.string.server_rules),
        subtitle = stringResource(
            when {
                support == ServerRulesSupport.CHECKING -> R.string.server_rules_checking
                support == ServerRulesSupport.UNAVAILABLE && !on -> R.string.server_rules_unavailable
                on -> R.string.server_rules_on
                else -> R.string.server_rules_off
            },
        ),
        enabled = !working && (support == ServerRulesSupport.AVAILABLE || on),
        trailing = {
            if (working || support == ServerRulesSupport.CHECKING) {
                CircularProgressIndicator(Modifier.padding(Space.xs))
            } else {
                Switch(checked = on, onCheckedChange = null)
            }
        },
        onClick = { viewModel.set(account, !on) },
    )
    result?.let { r ->
        AlertDialog(
            onDismissRequest = viewModel::shown,
            text = {
                Text(
                    when (r) {
                        is ServerRulesResult.OtherFilters -> stringResource(R.string.server_rules_other, r.name)
                        is ServerRulesResult.Failed -> stringResource(R.string.server_rules_failed, r.reason)
                        ServerRulesResult.Done -> ""
                    },
                )
            },
            confirmButton = { TextButton(onClick = viewModel::shown) { Text(stringResource(R.string.folders_ok)) } },
        )
    }
}
